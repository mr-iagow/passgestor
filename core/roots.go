package core

import (
	"crypto/tls"
	"crypto/x509"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"sync"
)

// Diretórios de autoridades certificadoras do Android, em ordem de preferência.
// No Android 14+ as CAs são atualizadas pelo módulo Conscrypt (APEX) e o
// /system/etc/security/cacerts pode ficar desatualizado. O Go 1.26.12 só lê
// /system/etc/security/cacerts e /data/misc/keychain/certs-added
// (crypto/x509/root_linux.go), nunca o diretório do APEX.
//
// Limitação: CAs desativadas pelo usuário em Ajustes do Android
// (/data/misc/keychain/cacerts-removed) não são excluídas aqui; e CAs
// instaladas pelo usuário não são confiadas (como no padrão do Android 7+).
var androidCADirs = []string{
	"/apex/com.android.conscrypt/cacerts",
	"/system/etc/security/cacerts",
}

// baseTransport é o transporte HTTP compartilhado pelas Session (o callRecorder
// fica por fora). Fora do Android é o http.DefaultTransport.
var baseTransport = sync.OnceValue(func() http.RoundTripper {
	if runtime.GOOS != "android" {
		return http.DefaultTransport
	}
	pool := firstCAPool(androidCADirs)
	if pool == nil {
		return http.DefaultTransport // raízes padrão do Go
	}
	t := http.DefaultTransport.(*http.Transport).Clone()
	// Verificação de certificado continua normal; só troca as raízes.
	t.TLSClientConfig = &tls.Config{RootCAs: pool}
	return t
})

// firstCAPool devolve as CAs do primeiro diretório que carregar ao menos um
// certificado, ou nil se nenhum carregar.
func firstCAPool(dirs []string) *x509.CertPool {
	for _, d := range dirs {
		if pool, n := loadCADir(d); n > 0 {
			return pool
		}
	}
	return nil
}

// loadCADir lê os arquivos PEM de dir (um certificado por arquivo, nomes como
// xxxxxxxx.0) e devolve o pool e quantos arquivos foram aceitos. Arquivos
// ilegíveis ou sem certificado PEM válido são ignorados; subdiretórios também.
func loadCADir(dir string) (*x509.CertPool, int) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, 0
	}
	pool := x509.NewCertPool()
	n := 0
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		data, err := os.ReadFile(filepath.Join(dir, e.Name()))
		if err != nil {
			continue
		}
		if pool.AppendCertsFromPEM(data) {
			n++
		}
	}
	return pool, n
}
