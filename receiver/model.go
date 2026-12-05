package main

import (
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"time"
	"unicode"
)

const chunkLimit = 8 << 20
const maxFile = int64(1 << 40)
const maxBatch = 2000
const maxPinTries = 5

var idPattern = regexp.MustCompile("^[a-f0-9]{32}$")
var hashPattern = regexp.MustCompile("^[a-f0-9]{64}$")
var errName = errors.New("nom de fichier interdit")

type device struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}
type offer struct {
	ID       string    `json:"id"`
	Name     string    `json:"name"`
	Code     string    `json:"code"`
	Until    time.Time `json:"-"`
	Decision string    `json:"decision"`
	Token    string    `json:"-"`
}
type item struct {
	Name      string `json:"name"`
	Size      int64  `json:"size"`
	Hash      string `json:"hash"`
	Modified  int64  `json:"modified"`
	Path      string `json:"path,omitempty"`
	Done      bool   `json:"done,omitempty"`
	Duplicate bool   `json:"duplicate,omitempty"`
}
type batch struct {
	ID       string    `json:"id"`
	Owner    string    `json:"owner"`
	Name     string    `json:"name"`
	Decision string    `json:"decision"`
	Created  time.Time `json:"created"`
	Folder   string    `json:"folder"`
	Files    []item    `json:"files"`
}
type state struct {
	Folder  string            `json:"folder"`
	Auto    bool              `json:"auto"`
	Devices map[string]device `json:"devices"`
	Batches map[string]*batch `json:"batches"`
}
type receiver struct {
	mu      sync.Mutex
	publish sync.Mutex
	state
	dir         string
	fingerprint string
	pairing     time.Time
	pin         string // One-time 4-digit code shown on the desktop while pairing is open.
	pinTries    int
	offers      map[string]*offer
	uploads     map[string]struct{}
	slots       chan struct{}
}

func newReceiver(dir, folder, fingerprint string) (*receiver, error) {
	s := &receiver{dir: dir, fingerprint: fingerprint, offers: map[string]*offer{}, uploads: map[string]struct{}{}, slots: make(chan struct{}, 4)}
	s.state = state{Folder: folder, Devices: map[string]device{}, Batches: map[string]*batch{}}
	data, err := os.ReadFile(filepath.Join(dir, "state.json"))
	if errors.Is(err, os.ErrNotExist) {
		return s, nil
	}
	if err != nil {
		return nil, err
	}
	if err = json.Unmarshal(data, &s.state); err != nil {
		return nil, err
	}
	if s.Devices == nil || s.Batches == nil || s.Folder == "" {
		return nil, errors.New("état incomplet")
	}
	return s, nil
}

func (s *receiver) save() error {
	data, err := json.Marshal(s.state)
	if err != nil {
		return err
	}
	return atomicWrite(filepath.Join(s.dir, "state.json"), data)
}

func reply(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func fail(w http.ResponseWriter, status int, message string) {
	reply(w, status, map[string]string{"error": message})
}

func decode(w http.ResponseWriter, r *http.Request, max int64, v any) bool {
	d := json.NewDecoder(http.MaxBytesReader(w, r.Body, max))
	d.DisallowUnknownFields()
	if err := d.Decode(v); err != nil {
		fail(w, 400, "Demande invalide.")
		return false
	}
	if err := d.Decode(new(any)); err != io.EOF {
		fail(w, 400, "Demande invalide.")
		return false
	}
	return true
}

func bearer(r *http.Request) string {
	token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	if !ok || !hashPattern.MatchString(token) {
		return ""
	}
	return token
}

func safeName(name string) error {
	if len(name) == 0 || len(name) > 240 || strings.TrimSpace(name) != name || strings.HasPrefix(name, ".") || strings.ContainsAny(name, "/\\:") {
		return errName
	}
	if runtime.GOOS == "windows" && (!filepath.IsLocal(name) || windowsDeviceName(name) ||
		strings.HasSuffix(name, ".") || strings.ContainsAny(name, `<>"|?*`)) {
		return errName
	}
	for _, r := range name {
		if unicode.IsControl(r) || unicode.Is(unicode.Cf, r) || r == unicode.ReplacementChar {
			return errName
		}
	}
	return nil
}

func windowsDeviceName(name string) bool {
	stem, _, _ := strings.Cut(name, ".")
	stem = strings.ToUpper(strings.TrimRight(stem, " "))
	switch stem {
	case "CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$":
		return true
	}
	if suffix, ok := strings.CutPrefix(stem, "COM"); ok {
		return windowsDeviceNumber(suffix)
	}
	if suffix, ok := strings.CutPrefix(stem, "LPT"); ok {
		return windowsDeviceNumber(suffix)
	}
	return false
}

func windowsDeviceNumber(value string) bool {
	return value != "" && strings.Count(value, "") == 2 && strings.Contains("123456789¹²³", value)
}

func safeDevice(name string) bool {
	if len(name) < 1 || len(name) > 120 {
		return false
	}
	for _, r := range name {
		if unicode.IsControl(r) || unicode.Is(unicode.Cf, r) {
			return false
		}
	}
	return true
}

func (s *receiver) remote() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("POST /v1/pair", s.startPair)
	m.HandleFunc("GET /v1/pair", s.finishPair)
	m.HandleFunc("POST /v1/batch", s.startBatch)
	m.HandleFunc("GET /v1/batch/{id}", s.batchStatus)
	m.HandleFunc("DELETE /v1/batch/{id}", s.cancelBatch)
	m.HandleFunc("GET /v1/batch/{id}/file/{index}", s.fileStatus)
	m.HandleFunc("PUT /v1/batch/{id}/file/{index}", s.writeChunk)
	m.HandleFunc("POST /v1/batch/{id}/file/{index}", s.finishFile)
	return m
}

func (s *receiver) startPair(w http.ResponseWriter, r *http.Request) {
	var request struct {
		Name string `json:"name"`
		Pin  string `json:"pin"`
	}
	if !decode(w, r, 1024, &request) {
		return
	}
	if !safeDevice(request.Name) {
		fail(w, 400, "Nom de téléphone invalide.")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	now := time.Now()
	for id, o := range s.offers {
		if !now.Before(o.Until) {
			delete(s.offers, id)
		}
	}
	if !now.Before(s.pairing) || s.pin == "" {
		fail(w, 403, "Ouvre l’appairage sur l’ordinateur.")
		return
	}
	if subtle.ConstantTimeCompare([]byte(request.Pin), []byte(s.pin)) != 1 {
		// A 4-digit code is guessable: close the pairing window after a few wrong tries.
		if s.pinTries++; s.pinTries >= maxPinTries {
			s.pairing, s.pin = time.Time{}, ""
			fail(w, 403, "Trop d’essais. Rouvre l’appairage sur l’ordinateur.")
			return
		}
		fail(w, 403, "Code incorrect.")
		return
	}
	if len(s.offers) >= 12 {
		fail(w, 429, "Trop de demandes d’appairage.")
		return
	}
	token := secret(32)
	o := &offer{ID: secret(16), Name: request.Name, Code: secret(3), Decision: "pending", Until: s.pairing, Token: token}
	s.offers[digest([]byte(token))] = o
	reply(w, 201, map[string]string{"ticket": token, "code": o.Code})
}
func (s *receiver) finishPair(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	o := s.offers[digest([]byte(bearer(r)))]
	if o == nil || !time.Now().Before(o.Until) {
		fail(w, 404, "Appairage expiré.")
		return
	}
	ans := map[string]string{"decision": o.Decision}
	if o.Decision == "accepted" {
		ans["token"] = o.Token
	}
	reply(w, 200, ans)
}

func (s *receiver) control(control string) http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("GET /snapshot", s.snapshot)
	m.HandleFunc("POST /pair/open", func(w http.ResponseWriter, r *http.Request) {
		s.mu.Lock()
		defer s.mu.Unlock()
		s.pairing = time.Now().Add(2 * time.Minute)
		s.pin, s.pinTries = pairPin(), 0
		reply(w, 200, map[string]string{"code": s.pin})
	})
	m.HandleFunc("POST /pair/decision", s.pairDecision)
	m.HandleFunc("POST /batch/decision", s.batchDecision)
	m.HandleFunc("POST /device/remove", s.removeDevice)
	m.HandleFunc("POST /settings", s.settings)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if subtle.ConstantTimeCompare([]byte(bearer(r)), []byte(control)) != 1 {
			fail(w, 401, "Accès refusé.")
			return
		}
		m.ServeHTTP(w, r)
	})
}

func (s *receiver) pairDecision(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID     string `json:"id"`
		Accept bool   `json:"accept"`
	}
	if !decode(w, r, 1024, &req) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	for key, o := range s.offers {
		if o.ID != req.ID || o.Decision != "pending" || !time.Now().Before(o.Until) {
			continue
		}
		if req.Accept {
			s.Devices[key] = device{ID: o.ID, Name: o.Name}
			if s.save() != nil {
				delete(s.Devices, key)
				fail(w, 500, "Écriture impossible.")
				return
			}
			o.Decision = "accepted"
			s.pairing = time.Time{}
			for _, other := range s.offers {
				if other.Decision == "pending" {
					other.Decision = "refused"
				}
			}
		} else {
			o.Decision = "refused"
		}
		reply(w, 200, true)
		return
	}
	fail(w, 404, "Demande expirée.")
}

func (s *receiver) removeDevice(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID string `json:"id"`
	}
	if !decode(w, r, 1024, &req) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	for key, d := range s.Devices {
		if d.ID != req.ID {
			continue
		}
		delete(s.Devices, key)
		changed := make(map[*batch]string)
		for _, b := range s.Batches {
			if b.Owner == d.ID && (b.Decision == "pending" || b.Decision == "accepted") && pendingFiles(b) {
				changed[b] = b.Decision
				b.Decision = "cancelled"
			}
		}
		if s.save() != nil {
			s.Devices[key] = d
			for b, decision := range changed {
				b.Decision = decision
			}
			fail(w, 500, "Écriture impossible.")
			return
		}
		for b := range changed {
			s.clearParts(b)
		}
		delete(s.offers, key)
		reply(w, 200, true)
		return
	}
	fail(w, 404, "Téléphone introuvable.")
}

func (s *receiver) settings(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Folder *string `json:"folder"`
		Auto   *bool   `json:"auto"`
	}
	if !decode(w, r, 32768, &req) {
		return
	}
	if req.Folder != nil {
		info, err := os.Stat(*req.Folder)
		if err != nil || !info.IsDir() || !filepath.IsAbs(*req.Folder) {
			fail(w, 400, "Dossier indisponible.")
			return
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	previousFolder, previousAuto := s.Folder, s.Auto
	if req.Folder != nil {
		s.Folder = *req.Folder
	}
	if req.Auto != nil {
		s.Auto = *req.Auto
	}
	if s.save() != nil {
		s.Folder, s.Auto = previousFolder, previousAuto
		fail(w, 500, "Écriture impossible.")
		return
	}
	reply(w, 200, true)
}
