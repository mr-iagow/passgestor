package core

// Carga das CAs do Android (achado B3) a partir de diretórios temporários.

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"math/big"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"testing"
	"time"
)

func rootsGenCA(t *testing.T, name string) (*x509.Certificate, []byte) {
	t.Helper()
	k, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	tpl := &x509.Certificate{
		SerialNumber: big.NewInt(time.Now().UnixNano()), Subject: pkix.Name{CommonName: name},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour),
		IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign,
	}
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	if err != nil {
		t.Fatal(err)
	}
	c, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	return c, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
}

func rootsWrite(t *testing.T, dir, name string, data []byte) {
	t.Helper()
	if err := os.WriteFile(filepath.Join(dir, name), data, 0o600); err != nil {
		t.Fatal(err)
	}
}

func TestRootsLoadCADir(t *testing.T) {
	dir := t.TempDir()
	ca1, pem1 := rootsGenCA(t, "CA Um")
	ca2, pem2 := rootsGenCA(t, "CA Dois")
	other, _ := rootsGenCA(t, "CA Fora")
	// Como no Android: PEM seguido do texto do certificado.
	rootsWrite(t, dir, "1a2b3c4d.0", append(pem1, []byte("Certificate:\n    Data: ...\n")...))
	rootsWrite(t, dir, "5e6f7a8b.0", pem2)
	rootsWrite(t, dir, "invalido.0", []byte("-----BEGIN CERTIFICATE-----\nnao-e-base64\n-----END CERTIFICATE-----\n"))
	rootsWrite(t, dir, "texto.txt", []byte("qualquer coisa"))
	if err := os.Mkdir(filepath.Join(dir, "subdir"), 0o700); err != nil {
		t.Fatal(err)
	}

	pool, n := loadCADir(dir)
	if n != 2 {
		t.Fatalf("carregou %d arquivos, esperava 2 (inválidos ignorados)", n)
	}
	for _, c := range []*x509.Certificate{ca1, ca2} {
		if _, err := c.Verify(x509.VerifyOptions{Roots: pool}); err != nil {
			t.Fatalf("%s deveria estar no pool: %v", c.Subject.CommonName, err)
		}
	}
	if _, err := other.Verify(x509.VerifyOptions{Roots: pool}); err == nil {
		t.Fatal("CA fora do diretório não deveria ser confiada")
	}
}

func TestRootsFirstCAPool(t *testing.T) {
	missing := filepath.Join(t.TempDir(), "nao-existe")
	empty := t.TempDir()
	onlyBad := t.TempDir()
	rootsWrite(t, onlyBad, "ruim.0", []byte("lixo"))
	good := t.TempDir()
	ca, pemCA := rootsGenCA(t, "CA Boa")
	rootsWrite(t, good, "abcdef01.0", pemCA)
	later := t.TempDir()
	caLater, pemLater := rootsGenCA(t, "CA Depois")
	rootsWrite(t, later, "abcdef02.0", pemLater)

	if p := firstCAPool([]string{missing, empty, onlyBad}); p != nil {
		t.Fatal("sem nenhum certificado carregado deveria devolver nil (usa o padrão do Go)")
	}
	p := firstCAPool([]string{missing, empty, onlyBad, good, later})
	if p == nil {
		t.Fatal("deveria usar o primeiro diretório com certificado")
	}
	if _, err := ca.Verify(x509.VerifyOptions{Roots: p}); err != nil {
		t.Fatalf("CA do primeiro diretório válido não está no pool: %v", err)
	}
	if _, err := caLater.Verify(x509.VerifyOptions{Roots: p}); err == nil {
		t.Fatal("só o primeiro diretório válido deve ser usado")
	}
}

// Fora do Android o transporte é o padrão do Go, e ele continua validando
// certificado (autoassinado do httptest é recusado).
func TestRootsTransportPadrao(t *testing.T) {
	if runtime.GOOS == "android" {
		t.Skip("teste para sistemas que não são Android")
	}
	if baseTransport() != http.DefaultTransport {
		t.Fatal("fora do Android deveria usar http.DefaultTransport")
	}
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {}))
	defer srv.Close()
	if _, err := (&http.Client{Transport: baseTransport()}).Get(srv.URL); err == nil {
		t.Fatal("certificado autoassinado deveria ser recusado")
	}
	if tr, ok := http.DefaultTransport.(*http.Transport); ok && tr.TLSClientConfig != nil && tr.TLSClientConfig.InsecureSkipVerify {
		t.Fatal("InsecureSkipVerify ligado")
	}
}
