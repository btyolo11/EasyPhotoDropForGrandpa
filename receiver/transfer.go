package main

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

func (s *receiver) caller(r *http.Request) (device, bool) {
	token := bearer(r)
	d, ok := s.Devices[digest([]byte(token))]
	return d, token != "" && ok
}

func (s *receiver) owned(w http.ResponseWriter, r *http.Request) *batch {
	d, ok := s.caller(r)
	if !ok {
		fail(w, 401, "Mac et téléphone à réappairer.")
		return nil
	}
	b := s.Batches[r.PathValue("id")]
	if b == nil || b.Owner != d.ID {
		fail(w, 404, "Transfert introuvable.")
		return nil
	}
	return b
}

func (s *receiver) startBatch(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	_, authorized := s.caller(r)
	s.mu.Unlock()
	if !authorized {
		fail(w, 401, "Mac et téléphone à réappairer.")
		return
	}
	var q struct {
		ID    string `json:"id"`
		Files []item `json:"files"`
	}
	if !decode(w, r, 2<<20, &q) {
		return
	}
	if !idPattern.MatchString(q.ID) || len(q.Files) < 1 || len(q.Files) > maxBatch {
		fail(w, 400, "Sélection invalide.")
		return
	}
	for _, f := range q.Files {
		if safeName(f.Name) != nil || f.Size < 0 || f.Size > maxFile || !hashPattern.MatchString(f.Hash) || f.Modified < 0 || f.Modified > 253402300799000 || f.Path != "" || f.Done || f.Duplicate {
			fail(w, 400, "Un des fichiers ne peut pas être envoyé.")
			return
		}
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	d, ok := s.caller(r)
	if !ok {
		fail(w, 401, "Appairage révoqué.")
		return
	}
	if b := s.Batches[q.ID]; b != nil {
		if b.Owner != d.ID || len(b.Files) != len(q.Files) {
			fail(w, 409, "Identifiant déjà utilisé.")
			return
		}
		for i, f := range q.Files {
			p := b.Files[i]
			if p.Name != f.Name || p.Size != f.Size || p.Hash != f.Hash || p.Modified != f.Modified {
				fail(w, 409, "La sélection a changé.")
				return
			}
		}
		reply(w, 200, map[string]string{"decision": b.Decision})
		return
	}
	open := 0
	for _, b := range s.Batches {
		if (b.Decision == "pending" || b.Decision == "accepted") && pendingFiles(b) {
			open++
		}
	}
	if open >= 20 {
		fail(w, 429, "Trop de transferts ouverts sur l’ordinateur.")
		return
	}
	decision := "pending"
	if s.Auto {
		decision = "accepted"
	}
	s.Batches[q.ID] = &batch{ID: q.ID, Owner: d.ID, Name: d.Name, Decision: decision, Created: time.Now(), Folder: s.Folder, Files: q.Files}
	if s.save() != nil {
		delete(s.Batches, q.ID)
		fail(w, 500, "Écriture impossible.")
		return
	}
	reply(w, 201, map[string]string{"decision": decision})
}

func pendingFiles(b *batch) bool {
	for _, f := range b.Files {
		if !f.Done {
			return true
		}
	}
	return false
}

func (s *receiver) batchStatus(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if b := s.owned(w, r); b != nil {
		reply(w, 200, map[string]string{"decision": b.Decision})
	}
}

func (s *receiver) changeBatch(w http.ResponseWriter, b *batch, decision string) {
	previous := b.Decision
	b.Decision = decision
	if s.save() != nil {
		b.Decision = previous
		fail(w, 500, "Écriture impossible.")
		return
	}
	if decision == "cancelled" || decision == "refused" {
		s.clearParts(b)
	}
	reply(w, 200, true)
}

func (s *receiver) clearParts(b *batch) {
	for i := range b.Files {
		path := s.part(b.ID, i)
		if _, active := s.uploads[path]; !active {
			_ = os.Remove(path)
		}
	}
}

func (s *receiver) batchDecision(w http.ResponseWriter, r *http.Request) {
	var req struct {
		ID     string `json:"id"`
		Accept bool   `json:"accept"`
		Cancel bool   `json:"cancel"`
	}
	if !decode(w, r, 1024, &req) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	b := s.Batches[req.ID]
	if b == nil || (b.Decision != "pending" && !(req.Cancel && b.Decision == "accepted")) || !pendingFiles(b) {
		fail(w, 404, "Demande introuvable.")
		return
	}
	decision := "refused"
	if req.Accept {
		decision = "accepted"
	}
	if req.Cancel {
		decision = "cancelled"
	}
	s.changeBatch(w, b, decision)
}

func (s *receiver) cancelBatch(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if b := s.owned(w, r); b != nil {
		if pendingFiles(b) {
			s.changeBatch(w, b, "cancelled")
			return
		}
		reply(w, 200, true)
	}
}

func (s *receiver) part(id string, i int) string {
	return filepath.Join(s.dir, fmt.Sprintf("%s-%d.part", id, i))
}
func offset(path string) int64 {
	info, err := os.Stat(path)
	if err != nil {
		return 0
	}
	return info.Size()
}

func (s *receiver) chooseFile(w http.ResponseWriter, r *http.Request) (*batch, int) {
	b := s.owned(w, r)
	if b == nil {
		return nil, 0
	}
	if b.Decision != "accepted" {
		fail(w, 403, "Envoi non autorisé.")
		return nil, 0
	}
	i, err := strconv.Atoi(r.PathValue("index"))
	if err != nil || i < 0 || i >= len(b.Files) {
		fail(w, 404, "Fichier introuvable.")
		return nil, 0
	}
	return b, i
}

func (s *receiver) fileStatus(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if b, i := s.chooseFile(w, r); b != nil {
		f := b.Files[i]
		n := offset(s.part(b.ID, i))
		if f.Done {
			n = f.Size
		}
		reply(w, 200, map[string]any{"offset": n, "done": f.Done, "duplicate": f.Duplicate})
	}
}

func (s *receiver) lockFile(w http.ResponseWriter, r *http.Request) (*batch, int, item, string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	b, i := s.chooseFile(w, r)
	if b == nil {
		return nil, 0, item{}, ""
	}
	f := b.Files[i]
	if f.Done {
		reply(w, 200, map[string]any{"offset": f.Size, "done": true, "duplicate": f.Duplicate})
		return nil, 0, item{}, ""
	}
	p := s.part(b.ID, i)
	if _, busy := s.uploads[p]; busy {
		fail(w, 409, "Un envoi est déjà en cours.")
		return nil, 0, item{}, ""
	}
	select {
	case s.slots <- struct{}{}:
	default:
		fail(w, 429, "L’ordinateur reçoit déjà plusieurs fichiers.")
		return nil, 0, item{}, ""
	}
	s.uploads[p] = struct{}{}
	return b, i, f, p
}

func (s *receiver) unlockFile(b *batch, p string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if b.Decision == "cancelled" || b.Decision == "refused" {
		_ = os.Remove(p)
	}
	delete(s.uploads, p)
	<-s.slots
}

func (s *receiver) writeChunk(w http.ResponseWriter, r *http.Request) {
	b, _, f, p := s.lockFile(w, r)
	if b == nil {
		return
	}
	defer s.unlockFile(b, p)
	start, err := strconv.ParseInt(r.Header.Get("X-Offset"), 10, 64)
	if err != nil || start < 0 || r.ContentLength < 1 || r.ContentLength > chunkLimit || start > f.Size || r.ContentLength > f.Size-start {
		fail(w, 400, "Bloc invalide.")
		return
	}
	if offset(p) != start {
		fail(w, 409, "Position du transfert modifiée.")
		return
	}
	out, err := os.OpenFile(p, os.O_CREATE|os.O_WRONLY, 0600)
	if err != nil {
		fail(w, 507, "Écriture impossible sur l’ordinateur.")
		return
	}
	defer out.Close()
	if _, err = out.Seek(start, io.SeekStart); err != nil {
		fail(w, 507, "Écriture impossible sur l’ordinateur.")
		return
	}
	n, err := io.CopyN(out, r.Body, r.ContentLength)
	syncErr := out.Sync()
	if err != nil || syncErr != nil {
		fail(w, 503, "Bloc interrompu. Il peut être repris.")
		return
	}
	reply(w, 200, map[string]int64{"offset": start + n})
}

func hashFile(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := sha256.New()
	if _, err = io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

func matchFile(path string, f item) bool {
	info, err := os.Lstat(path)
	if err != nil || !info.Mode().IsRegular() || info.Size() != f.Size {
		return false
	}
	hash, err := hashFile(path)
	return err == nil && hash == f.Hash
}

func (s *receiver) publishFile(folder, part string, f item, known []string) (string, bool, error) {
	for _, path := range known {
		if matchFile(path, f) {
			return path, true, nil
		}
	}
	for i := 0; i < 10000; i++ {
		name := f.Name
		if i > 0 {
			ext := filepath.Ext(f.Name)
			name = fmt.Sprintf("%s (%d)%s", strings.TrimSuffix(f.Name, ext), i, ext)
		}
		path := filepath.Join(folder, name)
		if matchFile(path, f) {
			return path, true, nil
		}
		if _, err := os.Lstat(path); err == nil {
			continue
		} else if !errors.Is(err, os.ErrNotExist) {
			return "", false, err
		}
		// Prefer a hard link. Across volumes or on filesystems without links, use
		// a complete hidden sibling and an exclusive install when supported.
		if f.Modified > 0 {
			at := time.UnixMilli(f.Modified)
			if err := os.Chtimes(part, at, at); err != nil {
				return "", false, err
			}
		}
		err := os.Link(part, path)
		if errors.Is(err, os.ErrExist) {
			continue
		}
		if err == nil {
			return path, false, nil
		}
		err = copyIntoFolder(part, path, f)
		if errors.Is(err, os.ErrExist) {
			continue
		}
		return path, false, err
	}
	return "", false, errors.New("plus de nom libre")
}

func copyIntoFolder(part, path string, f item) error {
	in, err := os.Open(part)
	if err != nil {
		return err
	}
	defer in.Close()
	out, err := os.CreateTemp(filepath.Dir(path), ".photodrop-")
	if err != nil {
		return err
	}
	defer os.Remove(out.Name())
	_, err = io.Copy(out, in)
	if err == nil && f.Modified > 0 {
		at := time.UnixMilli(f.Modified)
		err = os.Chtimes(out.Name(), at, at)
	}
	if err == nil {
		err = out.Sync()
	}
	closeErr := out.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return exclusiveRename(out.Name(), path)
}

func (s *receiver) finishFile(w http.ResponseWriter, r *http.Request) {
	b, i, f, p := s.lockFile(w, r)
	if b == nil {
		return
	}
	defer s.unlockFile(b, p)
	if offset(p) != f.Size {
		fail(w, 409, "Fichier incomplet.")
		return
	}
	if f.Size == 0 {
		empty, err := os.OpenFile(p, os.O_CREATE|os.O_WRONLY, 0600)
		if err != nil {
			fail(w, 507, "Écriture impossible.")
			return
		}
		_ = empty.Close()
	}
	hash, err := hashFile(p)
	if err != nil {
		fail(w, 507, "Lecture impossible sur l’ordinateur.")
		return
	}
	if hash != f.Hash {
		if os.Remove(p) != nil {
			fail(w, 507, "Impossible de réinitialiser ce fichier.")
			return
		}
		fail(w, 422, "Intégrité incorrecte. Réessaie l’envoi.")
		return
	}
	s.publish.Lock()
	defer s.publish.Unlock()
	s.mu.Lock()
	d, ok := s.caller(r)
	if !ok || d.ID != b.Owner || b.Decision != "accepted" {
		s.mu.Unlock()
		fail(w, 403, "Envoi non autorisé.")
		return
	}
	var known []string
	for _, other := range s.Batches {
		for _, prior := range other.Files {
			if prior.Done && prior.Hash == f.Hash && filepath.Dir(prior.Path) == b.Folder {
				known = append(known, prior.Path)
			}
		}
	}
	folder := b.Folder
	s.mu.Unlock()
	path, dup, err := s.publishFile(folder, p, f, known)
	if err != nil {
		fail(w, 507, "Impossible d’enregistrer le fichier dans le dossier choisi.")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	f.Path, f.Duplicate, f.Done = path, dup, true
	previous := b.Files[i]
	b.Files[i] = f
	if s.save() != nil {
		b.Files[i] = previous
		fail(w, 500, "Historique impossible à enregistrer.")
		return
	}
	_ = os.Remove(p)
	reply(w, 200, map[string]any{"offset": f.Size, "done": true, "duplicate": dup})
}

type batchView struct {
	ID        string    `json:"id"`
	Name      string    `json:"name"`
	Decision  string    `json:"decision"`
	Created   time.Time `json:"created"`
	Count     int       `json:"count"`
	Total     int64     `json:"total"`
	Received  int64     `json:"received"`
	Completed int       `json:"completed"`
}

func (s *receiver) snapshot(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	offers := []offer{}
	devices := []device{}
	summaries := []batchView{}
	files := []item{}
	for _, d := range s.Devices {
		devices = append(devices, d)
	}
	sort.Slice(devices, func(i, j int) bool { return devices[i].Name < devices[j].Name })
	for _, o := range s.offers {
		if o.Decision == "pending" && time.Now().Before(o.Until) {
			offers = append(offers, *o)
		}
	}
	ordered := make([]*batch, 0, len(s.Batches))
	for _, b := range s.Batches {
		ordered = append(ordered, b)
	}
	sort.Slice(ordered, func(i, j int) bool { return ordered[i].Created.After(ordered[j].Created) })
	for _, b := range ordered {
		if len(summaries) >= 80 && len(files) >= 200 && !pendingFiles(b) {
			continue
		}
		view := batchView{ID: b.ID, Name: b.Name, Decision: b.Decision, Created: b.Created, Count: len(b.Files)}
		for i, f := range b.Files {
			view.Total += f.Size
			if f.Done {
				view.Completed++
				view.Received += f.Size
				if len(files) < 200 {
					files = append(files, f)
				}
			} else if b.Decision == "accepted" {
				view.Received += offset(s.part(b.ID, i))
			}
		}
		if len(summaries) < 80 || (view.Completed < view.Count && (view.Decision == "accepted" || view.Decision == "pending")) {
			summaries = append(summaries, view)
		}
	}
	reply(w, 200, map[string]any{"folder": s.Folder, "auto": s.Auto, "offers": offers, "devices": devices, "batches": summaries, "files": files})
}
