package main

import (
	"bytes"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"testing"
)

type fixture struct {
	t       *testing.T
	node    *receiver
	lan     *httptest.Server
	control http.Handler
	client  *http.Client
	key     string
	dir     string
	folder  string
	token   string
}

func setup(t *testing.T) *fixture {
	t.Helper()
	dir, folder := t.TempDir(), t.TempDir()
	cert, fingerprint, err := identity(dir)
	if err != nil {
		t.Fatal(err)
	}
	node, err := newReceiver(dir, folder, fingerprint)
	if err != nil {
		t.Fatal(err)
	}
	server := httptest.NewUnstartedServer(node.remote())
	server.TLS = &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS13}
	server.StartTLS()
	t.Cleanup(server.Close)
	transport := &http.Transport{TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS13, InsecureSkipVerify: true,
		VerifyPeerCertificate: func(raw [][]byte, _ [][]*x509.Certificate) error {
			if len(raw) != 1 || digest(raw[0]) != fingerprint {
				return errors.New("certificate pin mismatch")
			}
			return nil
		},
	}}
	t.Cleanup(transport.CloseIdleConnections)
	key := secret(32)
	return &fixture{t: t, node: node, lan: server, control: node.control(key), client: &http.Client{Transport: transport},
		key: key, dir: dir, folder: folder}
}

func (f *fixture) desk(method, path string, data any, status int) []byte {
	f.t.Helper()
	payload, err := json.Marshal(data)
	if err != nil {
		f.t.Fatal(err)
	}
	r := httptest.NewRequest(method, path, bytes.NewReader(payload))
	r.Header.Set("Authorization", "Bearer "+f.key)
	w := httptest.NewRecorder()
	f.control.ServeHTTP(w, r)
	if w.Code != status {
		f.t.Fatalf("%s %s: %d != %d, %s", method, path, w.Code, status, w.Body)
	}
	return w.Body.Bytes()
}

func (f *fixture) request(method, path, token string, body io.Reader, at int64, status int) []byte {
	f.t.Helper()
	req, err := http.NewRequest(method, f.lan.URL+path, body)
	if err != nil {
		f.t.Fatal(err)
	}
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("X-Offset", fmt.Sprint(at))
	res, err := f.client.Do(req)
	if err != nil {
		f.t.Fatal(err)
	}
	defer res.Body.Close()
	data, err := io.ReadAll(res.Body)
	if err != nil {
		f.t.Fatal(err)
	}
	if res.StatusCode != status {
		f.t.Fatalf("%s %s: %d != %d, %s", method, path, res.StatusCode, status, data)
	}
	return data
}

func payload(v any) io.Reader {
	data, err := json.Marshal(v)
	if err != nil {
		panic(err)
	}
	return bytes.NewReader(data)
}

func parsed[T any](t *testing.T, data []byte) T {
	t.Helper()
	var v T
	if err := json.Unmarshal(data, &v); err != nil {
		t.Fatal(err)
	}
	return v
}

func (f *fixture) pair(accept bool) string {
	f.t.Helper()
	code := parsed[map[string]string](f.t, f.desk("POST", "/pair/open", nil, 200))["code"]
	if !regexp.MustCompile(`^[0-9]{4}$`).MatchString(code) {
		f.t.Fatalf("pairing code is not 4 digits: %q", code)
	}
	data := f.request("POST", "/v1/pair", "", payload(map[string]string{"name": "Galaxy A35", "pin": code}), 0, 201)
	ticket := parsed[map[string]string](f.t, data)["ticket"]
	snapshot := parsed[struct{ Offers []offer }](f.t, f.desk("GET", "/snapshot", nil, 200))
	if len(snapshot.Offers) != 1 || snapshot.Offers[0].Code == "" {
		f.t.Fatal("missing confirmation")
	}
	f.desk("POST", "/pair/decision", map[string]any{"id": snapshot.Offers[0].ID, "accept": accept}, 200)
	result := parsed[map[string]string](f.t, f.request("GET", "/v1/pair", ticket, nil, 0, 200))
	if accept && result["token"] != ticket || !accept && result["token"] != "" {
		f.t.Fatal("wrong pairing token")
	}
	return result["token"]
}

func (f *fixture) batch(files ...item) string {
	f.t.Helper()
	id := secret(16)
	value := map[string]any{"id": id, "files": files}
	f.request("POST", "/v1/batch", f.token, payload(value), 0, 201)
	f.request("POST", "/v1/batch", f.token, payload(value), 0, 200)
	return id
}

func TestPairingTLSAndRevocation(t *testing.T) {
	f := setup(t)
	f.request("POST", "/v1/pair", "", payload(map[string]string{"name": "Galaxy A35"}), 0, 403)
	f.request("POST", "/v1/batch", secret(32), nil, 0, 401)
	f.pair(false)
	f.token = f.pair(true)
	if f.token == "" {
		t.Fatal("pair not approved")
	}

	wrong := &http.Client{Transport: &http.Transport{TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS13}}}
	if response, err := wrong.Get(f.lan.URL); err == nil {
		response.Body.Close()
		t.Fatal("self-signed certificate accepted automatically")
	}
	auth := httptest.NewRecorder()
	f.control.ServeHTTP(auth, httptest.NewRequest("GET", "/snapshot", nil))
	if auth.Code != 401 {
		t.Fatalf("unprotected local control: %d", auth.Code)
	}
	snapshot := parsed[struct{ Devices []device }](t, f.desk("GET", "/snapshot", nil, 200))
	f.desk("POST", "/device/remove", map[string]string{"id": snapshot.Devices[0].ID}, 200)
	f.request("POST", "/v1/batch", f.token, nil, 0, 401)
}

func TestPairingPinTries(t *testing.T) {
	f := setup(t)
	code := parsed[map[string]string](t, f.desk("POST", "/pair/open", nil, 200))["code"]
	wrong := fmt.Sprintf("%04d", (mustAtoi(t, code)+1)%10000)
	f.request("POST", "/v1/pair", "", payload(map[string]string{"name": "Galaxy A35"}), 0, 403)
	for i := 1; i < maxPinTries; i++ {
		f.request("POST", "/v1/pair", "", payload(map[string]string{"name": "Galaxy A35", "pin": wrong}), 0, 403)
	}
	// The window is now closed: even the right code is refused until the desktop reopens pairing.
	f.request("POST", "/v1/pair", "", payload(map[string]string{"name": "Galaxy A35", "pin": code}), 0, 403)
	code = parsed[map[string]string](t, f.desk("POST", "/pair/open", nil, 200))["code"]
	f.request("POST", "/v1/pair", "", payload(map[string]string{"name": "Galaxy A35", "pin": code}), 0, 201)
}

func mustAtoi(t *testing.T, s string) int {
	t.Helper()
	n, err := strconv.Atoi(s)
	if err != nil {
		t.Fatal(err)
	}
	return n
}

type brokenBody struct{ sent bool }

func (r *brokenBody) Read(buf []byte) (int, error) {
	if r.sent {
		return 0, io.ErrUnexpectedEOF
	}
	r.sent = true
	return copy(buf, "Photo"), nil
}

func TestInterruptedTransferSurvivesRestart(t *testing.T) {
	f := setup(t)
	f.token = f.pair(true)
	content := []byte("PhotoDrop original bytes")
	id := f.batch(item{Name: "échantillon.jpg", Size: int64(len(content)), Hash: digest(content), Modified: 1720000000000})
	path := "/v1/batch/" + id + "/file/0"
	f.request("PUT", path, f.token, bytes.NewReader(content), 0, 403)
	f.desk("POST", "/batch/decision", map[string]any{"id": id, "accept": true}, 200)

	req := httptest.NewRequest("PUT", path, &brokenBody{})
	req.ContentLength = int64(len(content))
	req.Header.Set("Authorization", "Bearer "+f.token)
	req.Header.Set("X-Offset", "0")
	w := httptest.NewRecorder()
	f.node.remote().ServeHTTP(w, req)
	if w.Code != 503 {
		t.Fatalf("interrupted chunk : %d", w.Code)
	}

	restarted, err := newReceiver(f.dir, f.folder, f.node.fingerprint)
	if err != nil {
		t.Fatal(err)
	}
	server := httptest.NewTLSServer(restarted.remote())
	defer server.Close()
	f.client = server.Client()
	f.lan = server
	position := parsed[map[string]any](t, f.request("GET", path, f.token, nil, 0, 200))["offset"]
	if position != float64(5) {
		t.Fatalf("resumed position: %v", position)
	}
	f.request("PUT", path, f.token, bytes.NewReader(content), 0, 409)
	f.request("PUT", path, f.token, bytes.NewReader(content[5:]), 5, 200)
	f.request("POST", path, f.token, nil, 0, 200)
	received, err := os.ReadFile(filepath.Join(f.folder, "échantillon.jpg"))
	if err != nil || !bytes.Equal(received, content) {
		t.Fatalf("unexpected output %q: %v", received, err)
	}
	stat, err := os.Stat(filepath.Join(f.folder, "échantillon.jpg"))
	if err != nil || stat.ModTime().UnixMilli() != 1720000000000 {
		t.Fatal("modification time was lost")
	}
}

func TestIntegrityDuplicatesAndCollisions(t *testing.T) {
	f := setup(t)
	f.token = f.pair(true)
	f.desk("POST", "/settings", map[string]bool{"auto": true}, 200)
	contents := []byte("example")
	manifest := item{Name: "image.jpg", Size: int64(len(contents)), Hash: digest(contents)}
	if err := os.WriteFile(filepath.Join(f.folder, "image.jpg"), []byte("existing"), 0600); err != nil {
		t.Fatal(err)
	}
	id := f.batch(manifest)
	path := "/v1/batch/" + id + "/file/0"
	f.request("PUT", path, f.token, strings.NewReader("corrupt"), 0, 200)
	f.request("POST", path, f.token, nil, 0, 422)
	if offset(f.node.part(id, 0)) != 0 {
		t.Fatal("bad partial not reset")
	}
	f.request("PUT", path, f.token, bytes.NewReader(contents), 0, 200)
	f.request("POST", path, f.token, nil, 0, 200)
	manifest.Name = "copie.jpg"
	id = f.batch(manifest)
	path = "/v1/batch/" + id + "/file/0"
	f.request("PUT", path, f.token, bytes.NewReader(contents), 0, 200)
	result := parsed[map[string]any](t, f.request("POST", path, f.token, nil, 0, 200))
	if result["duplicate"] != true {
		t.Fatal("duplicate not detected")
	}
	saved, err := os.ReadFile(filepath.Join(f.folder, "image (1).jpg"))
	if err != nil || !bytes.Equal(saved, contents) {
		t.Fatal("renamed file missing")
	}
	original, err := os.ReadFile(filepath.Join(f.folder, "image.jpg"))
	if err != nil || string(original) != "existing" {
		t.Fatal("original overwritten")
	}
	entries, err := os.ReadDir(f.folder)
	if err != nil || len(entries) != 2 {
		t.Fatalf("unexpected files: %v %v", entries, err)
	}
}

func TestPermissionFilenameAndCancellation(t *testing.T) {
	f := setup(t)
	f.token = f.pair(true)
	for _, name := range []string{"../test", "/tmp/test", "a\\b", "a:b", ".hidden", "a\n", "a\u202Eb"} {
		f.request("POST", "/v1/batch", f.token, payload(map[string]any{
			"id": secret(16), "files": []item{{Name: name, Size: 0, Hash: digest(nil)}},
		}), 0, 400)
	}
	data := []byte("incomplete")
	id := f.batch(item{Name: "vide.mp4", Size: int64(len(data)), Hash: digest(data)})
	path := "/v1/batch/" + id + "/file/0"
	f.desk("POST", "/batch/decision", map[string]any{"id": id, "accept": true}, 200)
	f.request("PUT", path, f.token, bytes.NewReader(data[:4]), 0, 200)
	f.request("DELETE", "/v1/batch/"+id, f.token, nil, 0, 200)
	if _, err := os.Stat(f.node.part(id, 0)); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("cancelled partial retained: %v", err)
	}
	f.request("POST", path, f.token, nil, 0, 403)
}

func TestLargeFilesAndParallelUploads(t *testing.T) {
	f := setup(t)
	f.token = f.pair(true)
	f.desk("POST", "/settings", map[string]bool{"auto": true}, 200)
	blocks := make([]byte, chunkLimit)
	for i := range blocks {
		blocks[i] = byte(i)
	}
	var source bytes.Buffer
	for i := 0; i < 5; i++ {
		_, _ = source.Write(blocks)
	}
	contents := source.Bytes()
	checks := digest(contents)
	id := f.batch(item{Name: "longue.mp4", Size: int64(len(contents)), Hash: checks},
		item{Name: "court.mp4", Size: int64(len(blocks)), Hash: digest(blocks)})
	// Use subtests with parallel clients, sharing the same receiver and batch.
	t.Run("workers", func(t *testing.T) {
		for i, data := range [][]byte{contents, blocks} {
			t.Run(fmt.Sprint(i), func(t *testing.T) {
				t.Parallel()
				local := *f
				local.t = t
				path := fmt.Sprintf("/v1/batch/%s/file/%d", id, i)
				for begin := 0; begin < len(data); begin += chunkLimit {
					end := min(len(data), begin+chunkLimit)
					local.request("PUT", path, f.token, bytes.NewReader(data[begin:end]), int64(begin), 200)
				}
				local.request("POST", path, f.token, nil, 0, 200)
			})
		}
	})
	got, err := hashFile(filepath.Join(f.folder, "longue.mp4"))
	if err != nil || got != checks {
		t.Fatalf("large file hash mismatch: %v", err)
	}
}

func TestIdentityIsStableAndPrivate(t *testing.T) {
	dir := t.TempDir()
	var fingerprints [2]string
	// The process creates its identity before it starts either listener.
	for i := range fingerprints {
		func() {
			_, pin, err := identity(dir)
			if err != nil {
				t.Fatal(err)
			}
			fingerprints[i] = pin
		}()
	}
	if fingerprints[0] == "" || fingerprints[0] != fingerprints[1] {
		t.Fatal("identity changed")
	}
	info, err := os.Stat(filepath.Join(dir, "identity.pem"))
	if err != nil || (runtime.GOOS != "windows" && info.Mode().Perm() != 0600) {
		t.Fatal("key is not private")
	}
}

func TestAlbumWithHundredsOfFiles(t *testing.T) {
	f := setup(t)
	f.token = f.pair(true)
	f.desk("POST", "/settings", map[string]bool{"auto": true}, 200)
	const count = 250
	files := make([]item, count)
	for i := range files {
		content := []byte(fmt.Sprintf("Original %03d", i))
		files[i] = item{Name: fmt.Sprintf("Photo %03d.jpg", i), Size: int64(len(content)), Hash: digest(content)}
	}
	id := f.batch(files...)
	for i := range files {
		content := []byte(fmt.Sprintf("Original %03d", i))
		path := fmt.Sprintf("/v1/batch/%s/file/%d", id, i)
		f.request("PUT", path, f.token, bytes.NewReader(content), 0, 200)
		f.request("POST", path, f.token, nil, 0, 200)
	}
	output, err := os.ReadDir(f.folder)
	if err != nil || len(output) != count {
		t.Fatalf("album incomplet : %d fichiers, %v", len(output), err)
	}
	snapshot := parsed[struct{ Batches []batchView }](t, f.desk("GET", "/snapshot", nil, 200))
	if len(snapshot.Batches) != 1 || snapshot.Batches[0].Completed != count {
		t.Fatal("état de l’album incohérent")
	}
}

func TestWindowsReservedFilenames(t *testing.T) {
	if runtime.GOOS != "windows" {
		t.Skip("Win32 filename rules")
	}
	for _, name := range []string{"NUL", "con.jpg", "com1.txt", "foo.", "foo?.jpg"} {
		if safeName(name) == nil {
			t.Fatalf("reserved Windows name accepted: %s", name)
		}
	}
	if err := safeName("photo été 2026.jpg"); err != nil {
		t.Fatal(err)
	}
}
