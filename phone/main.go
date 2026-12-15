// The Android activity supplies backup data on stdin and receives the result on stdout.
package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"embed"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"mime"
	"net"
	"net/http"
	"os"
	"regexp"
	"strings"
	"sync/atomic"
	"time"

	"go.lucor.dev/lancert-cli/internal/cli"
)

//go:embed index.html setup.js darcula.css style.css
var assets embed.FS

type submission struct {
	Method   string          `json:"method"`
	Name     string          `json:"name"`
	Address  string          `json:"address"`
	User     string          `json:"user"`
	Password string          `json:"password"`
	Guide    string          `json:"guide"`
	PIN      string          `json:"pin,omitempty"`
	Backup   json.RawMessage `json:"backup,omitempty"`
	Profiles json.RawMessage `json:"profiles,omitempty"`
}

// A backup holds the TV's profiles in the clear, or encrypted with a key derived from its PIN.
type backupFile struct {
	TippyTV  int             `json:"tippytv"`
	Profiles json.RawMessage `json:"profiles,omitempty"`
	Salt     []byte          `json:"salt,omitempty"`
	Nonce    []byte          `json:"nonce,omitempty"`
	Data     []byte          `json:"data,omitempty"`
}

const (
	backupRounds   = 600_000
	maxBackupBytes = 4 << 20
)

var (
	validPIN  = regexp.MustCompile(`^[0-9]{4,8}$`).MatchString
	errBackup = errors.New("invalid backup")
)

func backupCipher(pin string, salt []byte) (cipher.AEAD, error) {
	key, err := pbkdf2.Key(sha256.New, pin, salt, backupRounds, 32)
	if err != nil {
		return nil, err
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	return cipher.NewGCM(block)
}

func sealBackup(profiles []byte, pin string) ([]byte, error) {
	file := backupFile{TippyTV: 1}
	if pin == "" {
		file.Profiles = profiles
		return json.Marshal(file)
	}
	file.Salt = make([]byte, 16)
	if _, err := rand.Read(file.Salt); err != nil {
		return nil, err
	}
	aead, err := backupCipher(pin, file.Salt)
	if err != nil {
		return nil, err
	}
	file.Nonce = make([]byte, aead.NonceSize())
	if _, err := rand.Read(file.Nonce); err != nil {
		return nil, err
	}
	file.Data = aead.Seal(nil, file.Nonce, profiles, nil)
	return json.Marshal(file)
}

func openBackup(data []byte, pin string) (json.RawMessage, error) {
	var file backupFile
	if json.Unmarshal(data, &file) != nil || file.TippyTV != 1 {
		return nil, errBackup
	}
	profiles := []byte(file.Profiles)
	if file.Data != nil {
		if !validPIN(pin) || file.Profiles != nil || len(file.Salt) != 16 {
			return nil, errBackup
		}
		aead, err := backupCipher(pin, file.Salt)
		if err != nil || len(file.Nonce) != aead.NonceSize() {
			return nil, errBackup
		}
		if profiles, err = aead.Open(nil, file.Nonce, file.Data, nil); err != nil {
			return nil, errBackup
		}
	}
	var list []json.RawMessage
	if json.Unmarshal(profiles, &list) != nil || len(list) == 0 {
		return nil, errBackup
	}
	return profiles, nil
}

// profiles is set when the TV opened the page to back up its profiles.
func setupHandler(origin, token string, profiles []byte, result chan<- submission) http.Handler {
	var used atomic.Bool
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Header().Set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		if "https://"+r.Host != origin {
			http.Error(w, "Unknown host", 421)
			return
		}
		if r.Method == "GET" {
			file := strings.TrimPrefix(r.URL.Path, "/")
			if file == "" || (file == "backup" && profiles != nil) {
				file = "index.html"
			}
			data, err := assets.ReadFile(file)
			if err != nil {
				http.NotFound(w, r)
				return
			}
			w.Header().Set("Content-Type", map[string]string{"index.html": "text/html; charset=utf-8", "setup.js": "text/javascript", "style.css": "text/css", "darcula.css": "text/css"}[file])
			_, _ = w.Write(data)
			return
		}
		if r.Method != "POST" || r.URL.Path != "/finish" {
			http.NotFound(w, r)
			return
		}
		if r.Header.Get("Origin") != origin || subtle.ConstantTimeCompare([]byte(r.Header.Get("Authorization")), []byte("Bearer "+token)) != 1 {
			http.Error(w, "Scan the code on the TV again.", http.StatusForbidden)
			return
		}
		kind, _, _ := mime.ParseMediaType(r.Header.Get("Content-Type"))
		if kind != "application/json" {
			http.Error(w, "Invalid form", http.StatusUnsupportedMediaType)
			return
		}
		var form submission
		dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, maxBackupBytes+4096))
		dec.DisallowUnknownFields()
		if dec.Decode(&form) != nil || dec.Decode(&struct{}{}) != io.EOF {
			http.Error(w, "Invalid form", http.StatusBadRequest)
			return
		}
		var file []byte
		switch {
		case form.Method == "cancel":
			form = submission{Method: "cancel"}
		case profiles != nil:
			if form.Method != "backup" || (form.PIN != "" && !validPIN(form.PIN)) {
				http.Error(w, "Enter a 4–8 digit PIN.", http.StatusBadRequest)
				return
			}
			var err error
			if file, err = sealBackup(profiles, form.PIN); err != nil {
				http.Error(w, "Backup unavailable", http.StatusInternalServerError)
				return
			}
			if len(file) > maxBackupBytes {
				http.Error(w, "Backup exceeds 4 MiB.", http.StatusRequestEntityTooLarge)
				return
			}
			form = submission{Method: "backup"}
		case form.Method == "restore":
			restored, err := openBackup(form.Backup, form.PIN)
			if err != nil {
				http.Error(w, "Check the backup file and PIN.", http.StatusBadRequest)
				return
			}
			form = submission{Method: "restore", Profiles: restored}
		case form.Method == "quick", form.Method == "jellyfin", form.Method == "xtream", form.Method == "playlist":
			if strings.TrimSpace(form.Address) == "" ||
				((form.Method == "xtream" || form.Method == "playlist") && strings.TrimSpace(form.Name) == "") ||
				((form.Method == "jellyfin" || form.Method == "xtream") && strings.TrimSpace(form.User) == "") ||
				(form.Method == "xtream" && form.Password == "") {
				http.Error(w, "Complete the required fields.", http.StatusBadRequest)
				return
			}
			form.PIN, form.Backup, form.Profiles = "", nil, nil
		default:
			http.Error(w, "Unknown sign-in method", http.StatusBadRequest)
			return
		}
		if !used.CompareAndSwap(false, true) {
			http.Error(w, "Setup already closed.", http.StatusGone)
			return
		}
		if file != nil {
			w.Header().Set("Content-Type", "application/json")
			if _, err := w.Write(file); err != nil {
				used.Store(false)
				return
			}
			if err := http.NewResponseController(w).Flush(); err != nil {
				used.Store(false)
				return
			}
		} else {
			w.WriteHeader(http.StatusNoContent)
		}
		result <- form
	})
}

func run() error {
	if len(os.Args) != 4 {
		return fmt.Errorf("missing network configuration")
	}
	ip := net.ParseIP(os.Args[1])
	if ip == nil || !ip.IsPrivate() {
		return fmt.Errorf("private network required")
	}
	// The first line carries the profiles to back up, or is empty for setup.
	input := bufio.NewReader(os.Stdin)
	profiles, err := input.ReadBytes('\n')
	if err != nil {
		return err
	}
	if profiles = bytes.TrimSpace(profiles); len(profiles) == 0 {
		profiles = nil
	}
	// A lost parent must release the socket even during issuance.
	go func() { _, _ = io.Copy(io.Discard, input); os.Exit(0) }()
	var details bytes.Buffer
	args := []string{"lancert", "--config-dir", os.Args[2], "--accept-terms", "--dns-server", net.JoinHostPort(os.Args[3], "53"), ip.String()}
	provisioned := make(chan error, 1)
	go func() {
		provisioned <- cli.Run(args, strings.NewReader(""), &details, io.Discard)
	}()
	select {
	case err := <-provisioned:
		if err != nil {
			return err
		}
	case <-time.After(3 * time.Minute):
		return fmt.Errorf("certificate setup timed out")
	}
	fields := map[string]string{}
	for _, line := range strings.Split(details.String(), "\n") {
		k, v, ok := strings.Cut(line, ": ")
		if ok {
			fields[k] = v
		}
	}
	host := fields["Hostname"]
	if !strings.HasSuffix(host, ".lancert.dev") {
		return fmt.Errorf("invalid host")
	}
	cert, err := tls.LoadX509KeyPair(fields["Certificate"], fields["Private key"])
	if err != nil {
		return err
	}
	ln, err := net.Listen("tcp", net.JoinHostPort(ip.String(), "0"))
	if err != nil {
		return err
	}
	defer func() { _ = ln.Close() }()
	origin := "https://" + net.JoinHostPort(host, fmt.Sprint(ln.Addr().(*net.TCPAddr).Port))
	nonce := make([]byte, 32)
	if _, err = rand.Read(nonce); err != nil {
		return err
	}
	token := base64.RawURLEncoding.EncodeToString(nonce)
	page := "/"
	if profiles != nil {
		page = "/backup"
	}
	result := make(chan submission, 1)
	server := http.Server{
		Handler:           setupHandler(origin, token, profiles, result),
		ReadHeaderTimeout: 4 * time.Second,
		ReadTimeout:       8 * time.Second,
		WriteTimeout:      8 * time.Second,
		IdleTimeout:       6 * time.Second,
		MaxHeaderBytes:    8192,
		ErrorLog:          log.New(io.Discard, "", 0),
		TLSConfig:         &tls.Config{Certificates: []tls.Certificate{cert}, MinVersion: tls.VersionTLS12},
	}
	stopped := make(chan error, 1)
	go func() { stopped <- server.ServeTLS(ln, "", "") }()
	output := json.NewEncoder(os.Stdout)
	if err = output.Encode(map[string]string{"url": origin + page + "#" + token}); err != nil {
		return err
	}
	select {
	case form := <-result:
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		defer cancel()
		if err := server.Shutdown(ctx); err != nil {
			_ = server.Close()
		}
		return output.Encode(form)
	case <-time.After(15 * time.Minute):
		_ = server.Close()
		return output.Encode(map[string]string{"method": "expired"})
	case err := <-stopped:
		return err
	}
}

func main() {
	if run() != nil {
		os.Exit(1)
	}
}
