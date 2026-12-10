package main

import (
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
)

const testOrigin = "https://tv.example:1234"

func post(h http.Handler, originHeader, token, body string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(http.MethodPost, testOrigin+"/finish", strings.NewReader(body))
	r.Header.Set("Content-Type", "application/json")
	r.Header.Set("Origin", originHeader)
	r.Header.Set("Authorization", "Bearer "+token)
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	return w
}

// A stale tab, a foreign origin, or a second tap must never submit another profile.
func TestSingleUse(t *testing.T) {
	result := make(chan submission, 2)
	h := setupHandler(testOrigin, "test-key", nil, result)
	request := func(originHeader, token, body string) int {
		return post(h, originHeader, token, body).Code
	}
	const form = `{"method":"xtream","address":"https://provider.example","name":"Home","user":"me","password":"example"}`
	if request("https://other.example", "test-key", form) != 403 || request(testOrigin, "old", form) != 403 || request(testOrigin, "test-key", `{"method":"xtream"}`) != 400 || request(testOrigin, "test-key", `{"method":"backup"}`) != 400 {
		t.Fatal("accepted invalid submission")
	}
	var wg sync.WaitGroup
	codes := make(chan int, 2)
	for range 2 {
		wg.Go(func() { codes <- request(testOrigin, "test-key", form) })
	}
	wg.Wait()
	seen := map[int]int{}
	seen[<-codes]++
	seen[<-codes]++
	if seen[204] != 1 || seen[410] != 1 || len(result) != 1 || (<-result).Method != "xtream" {
		t.Fatal("expected exactly one completed submission", seen)
	}
}

// Protected backups can be retried after a wrong PIN. Both formats preserve the profile.
func TestBackupRestore(t *testing.T) {
	const profiles = `[{"profile":["","","f117f990-0578-4e12-a7dd-66da96c9ff5c","Home","https://provider.example/channels.m3u","","",false],"favorites":{"one":"Channel One"}}]`
	backup := make(chan submission, 1)
	h := setupHandler(testOrigin, "test-key", []byte(profiles), backup)
	if post(h, testOrigin, "test-key", `{"method":"backup","pin":"12"}`).Code != 400 || post(h, testOrigin, "test-key", `{"method":"restore"}`).Code != 400 {
		t.Fatal("accepted invalid backup request")
	}
	protected := post(h, testOrigin, "test-key", `{"method":"backup","pin":"2468"}`)
	if protected.Code != 200 || strings.Contains(protected.Body.String(), "provider.example") || (<-backup).Method != "backup" {
		t.Fatal("expected an encrypted backup", protected.Code)
	}
	h = setupHandler(testOrigin, "test-key", []byte(profiles), backup)
	skipped := post(h, testOrigin, "test-key", `{"method":"backup"}`)
	if skipped.Code != 200 || (<-backup).Method != "backup" {
		t.Fatal("could not skip PIN")
	}
	plain := skipped.Body.Bytes()
	restore := func(h http.Handler, file []byte, pin string) int {
		body, _ := json.Marshal(submission{Method: "restore", Backup: file, PIN: pin})
		return post(h, testOrigin, "test-key", string(body)).Code
	}
	result := make(chan submission, 2)
	h = setupHandler(testOrigin, "test-key", nil, result)
	if restore(h, protected.Body.Bytes(), "") != 400 || restore(h, protected.Body.Bytes(), "1357") != 400 || restore(h, []byte(`{"tippytv":1,"profiles":[]}`), "") != 400 {
		t.Fatal("restored without a valid backup and PIN")
	}
	if restore(h, protected.Body.Bytes(), "2468") != 204 {
		t.Fatal("could not restore protected backup")
	}
	if form := <-result; form.Method != "restore" || form.PIN != "" || form.Backup != nil || string(form.Profiles) != profiles {
		t.Fatal("restored the wrong profiles", form)
	}
	h = setupHandler(testOrigin, "test-key", nil, result)
	if restore(h, plain, "") != 204 || string((<-result).Profiles) != profiles {
		t.Fatal("plain backup did not round trip")
	}
}

// A dropped transfer may be retried using the same pairing code.
type interruptedDownload struct{ *httptest.ResponseRecorder }

func (interruptedDownload) FlushError() error { return io.ErrClosedPipe }

func TestInterruptedBackup(t *testing.T) {
	result := make(chan submission, 1)
	handler := setupHandler(testOrigin, "test-key", []byte(`[{}]`), result)
	req := httptest.NewRequest(http.MethodPost, testOrigin+"/finish", strings.NewReader(`{"method":"backup"}`))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Origin", testOrigin)
	req.Header.Set("Authorization", "Bearer test-key")
	handler.ServeHTTP(interruptedDownload{httptest.NewRecorder()}, req)
	if len(result) != 0 || post(handler, testOrigin, "test-key", `{"method":"backup"}`).Code != 200 || len(result) != 1 {
		t.Fatal("interrupted download consumed the session")
	}
}
