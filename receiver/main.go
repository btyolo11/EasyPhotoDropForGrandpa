package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"log"
	"math/big"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

func atomicWrite(path string, data []byte) error {
	f, err := os.CreateTemp(filepath.Dir(path), ".photodrop-")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	if _, err = f.Write(data); err == nil {
		err = f.Sync()
	}
	closeErr := f.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return os.Rename(f.Name(), path)
}

func identity(dir string) (tls.Certificate, string, error) {
	path := filepath.Join(dir, "identity.pem")
	data, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		key, keyErr := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if keyErr != nil {
			return tls.Certificate{}, "", keyErr
		}
		serial, serialErr := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
		if serialErr != nil {
			return tls.Certificate{}, "", serialErr
		}
		cert := &x509.Certificate{SerialNumber: serial, Subject: pkix.Name{CommonName: "PhotoDrop"}, NotBefore: time.Now().Add(-24 * time.Hour), NotAfter: time.Now().AddDate(20, 0, 0), KeyUsage: x509.KeyUsageDigitalSignature, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}, BasicConstraintsValid: true}
		der, certErr := x509.CreateCertificate(rand.Reader, cert, cert, &key.PublicKey, key)
		if certErr != nil {
			return tls.Certificate{}, "", certErr
		}
		keyDER, marshalErr := x509.MarshalPKCS8PrivateKey(key)
		if marshalErr != nil {
			return tls.Certificate{}, "", marshalErr
		}
		data = append(pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: keyDER})...)
		err = atomicWrite(path, data)
	}
	if err != nil {
		return tls.Certificate{}, "", err
	}
	pair, err := tls.X509KeyPair(data, data)
	if err != nil {
		return pair, "", err
	}
	return pair, digest(pair.Certificate[0]), nil
}

// pairPin returns a uniformly random 4-digit code, such as "0427".
func pairPin() string {
	n, err := rand.Int(rand.Reader, big.NewInt(10000))
	if err != nil {
		panic(err)
	}
	return fmt.Sprintf("%04d", n.Int64())
}

func digest(b []byte) string { hash := sha256.Sum256(b); return hex.EncodeToString(hash[:]) }
func secret(n int) string {
	raw := make([]byte, n)
	if _, err := rand.Read(raw); err != nil {
		panic(err)
	}
	return hex.EncodeToString(raw)
}

func main() {
	if len(os.Args) != 3 {
		log.Fatal("Usage : photodrop-receiver DOSSIER_ETAT DOSSIER_RECEPTION")
	}
	control := strings.TrimSpace(os.Getenv("PHOTODROP_CONTROL"))
	if len(control) != 64 {
		log.Fatal("Clé locale absente")
	}
	if err := os.MkdirAll(os.Args[1], 0700); err != nil {
		log.Fatal(err)
	}
	if err := os.Chmod(os.Args[1], 0700); err != nil {
		log.Fatal(err)
	}
	if err := os.MkdirAll(os.Args[2], 0755); err != nil {
		log.Fatal(err)
	}
	cert, fingerprint, err := identity(os.Args[1])
	if err != nil {
		log.Fatal(err)
	}
	node, err := newReceiver(os.Args[1], os.Args[2], fingerprint)
	if err != nil {
		log.Fatal(err)
	}
	lan, err := net.Listen("tcp4", "0.0.0.0:0")
	if err != nil {
		log.Fatal(err)
	}
	local, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		log.Fatal(err)
	}
	config := &tls.Config{MinVersion: tls.VersionTLS13, Certificates: []tls.Certificate{cert}}
	remote := &http.Server{Handler: node.remote(), ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 4 * time.Minute, IdleTimeout: 30 * time.Second, MaxHeaderBytes: 8192}
	desktop := &http.Server{Handler: node.control(control), ReadHeaderTimeout: 3 * time.Second, ReadTimeout: 5 * time.Second, IdleTimeout: 10 * time.Second}
	if err := json.NewEncoder(os.Stdout).Encode(map[string]any{"lan": lan.Addr().(*net.TCPAddr).Port, "local": local.Addr().(*net.TCPAddr).Port, "id": fingerprint[:24]}); err != nil {
		log.Fatal(err)
	}
	go func() { log.Fatal(remote.Serve(tls.NewListener(lan, config))) }()
	// The pipe stays open while the desktop host is alive, including with its window closed.
	go func() { var one [1]byte; _, _ = os.Stdin.Read(one[:]); os.Exit(0) }()
	if err := desktop.Serve(local); err != nil {
		log.Fatal(fmt.Errorf("service local : %w", err))
	}
}
