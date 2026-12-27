package core

import (
	"fmt"
	"strings"
	"testing"
	"time"
)

// Apêndice B do RFC 6238: sementes ASCII de 20, 32 e 64 bytes, 8 dígitos, 30 s.
func TestTotpRFC6238ApendiceB(t *testing.T) {
	seeds := map[string]string{"SHA1": p4Seed1, "SHA256": p4Seed256, "SHA512": p4Seed512}
	vectors := []struct {
		t    int64
		algo string
		want string
	}{
		{59, "SHA1", "94287082"}, {59, "SHA256", "46119246"}, {59, "SHA512", "90693936"},
		{1111111109, "SHA1", "07081804"}, {1111111109, "SHA256", "68084774"}, {1111111109, "SHA512", "25091201"},
		{1111111111, "SHA1", "14050471"}, {1111111111, "SHA256", "67062674"}, {1111111111, "SHA512", "99943326"},
		{1234567890, "SHA1", "89005924"}, {1234567890, "SHA256", "91819424"}, {1234567890, "SHA512", "93441116"},
		{2000000000, "SHA1", "69279037"}, {2000000000, "SHA256", "90698825"}, {2000000000, "SHA512", "38618901"},
		{20000000000, "SHA1", "65353130"}, {20000000000, "SHA256", "77737706"}, {20000000000, "SHA512", "47863826"},
	}
	for _, v := range vectors {
		p, err := parseTOTP(b32Pad(seeds[v.algo]), v.algo, 8, 30)
		if err != nil {
			t.Fatal(err)
		}
		if got, _ := p.code(time.Unix(v.t, 0)); got != v.want {
			t.Errorf("%s T=%d: %s, quer %s", v.algo, v.t, got, v.want)
		}
	}
}

// Os casos do contrato: SHA1/6/30, SHA256/8/60 e SHA512/7/30, derivados dos
// vetores (o código de d dígitos são os d últimos do de 8; 60 s usa o contador
// T/60, igual ao do vetor de 30 s em 2T).
func TestTotpParametros(t *testing.T) {
	cases := []struct {
		algo           string
		seed           string
		digits, period int
		at             int64
		want           string
		remaining      int
	}{
		{"SHA1", p4Seed1, 6, 30, 59, "287082", 1},
		{"SHA1", p4Seed1, 6, 30, 1111111109, "081804", 1}, // zero à esquerda
		{"SHA1", p4Seed1, 6, 0, 1234567890, "005924", 30}, // período ausente = 30
		{"SHA256", p4Seed256, 8, 60, 60, "46119246", 60},
		{"SHA256", p4Seed256, 8, 60, 2222222160, "68084774", 60},
		{"SHA256", p4Seed256, 8, 60, 2222222219, "68084774", 1},
		{"SHA512", p4Seed512, 7, 30, 59, "0693936", 1},
		{"SHA512", p4Seed512, 7, 30, 1111111111, "9943326", 29},
		{"sha512", p4Seed512, 7, 30, 2000000000, "8618901", 10},
		{"", p4Seed1, 8, 30, 59, "94287082", 1}, // algoritmo ausente = SHA1
	}
	for _, c := range cases {
		p, err := parseTOTP(b32(c.seed), c.algo, c.digits, c.period)
		if err != nil {
			t.Fatalf("%+v: %v", c, err)
		}
		code, rem := p.code(time.Unix(c.at, 0))
		if code != c.want || rem != c.remaining {
			t.Errorf("%s/%d/%d t=%d: %s (%d s), quer %s (%d s)", c.algo, c.digits, c.period, c.at, code, rem, c.want, c.remaining)
		}
	}
}

// Limites do período: segundo 29 ainda é o código anterior; 30 troca.
func TestTotpLimitesDoPeriodo(t *testing.T) {
	p, _ := parseTOTP(b32(p4Seed1), "SHA1", 6, 30)
	base := int64(1111111110) // múltiplo de 30
	c29, r29 := p.code(time.Unix(base+29, 0))
	c30, r30 := p.code(time.Unix(base+30, 0))
	c0, r0 := p.code(time.Unix(base, 0))
	if c0 != c29 || c29 == c30 || r29 != 1 || r30 != 30 || r0 != 30 {
		t.Fatalf("limites: %s/%d %s/%d %s/%d", c0, r0, c29, r29, c30, r30)
	}
}

func TestTotpBase32Formatos(t *testing.T) {
	plain := b32(p4Seed1)
	padded := b32Pad(p4Seed256)
	ref1, _ := parseTOTP(plain, "SHA1", 6, 30)
	ref2, _ := parseTOTP(padded, "SHA256", 6, 30)
	now := time.Unix(1234567890, 0)
	want1, _ := ref1.code(now)
	want2, _ := ref2.code(now)
	for _, s := range []string{strings.ToLower(plain), plain[:4] + " " + plain[4:12] + "  " + plain[12:], " " + plain + " ", plain + "===="} {
		p, err := parseTOTP(s, "SHA1", 6, 30)
		if err != nil {
			t.Fatalf("base32 %q recusado: %v", s, err)
		}
		if got, _ := p.code(now); got != want1 {
			t.Fatalf("base32 %q: %s, quer %s", s, got, want1)
		}
	}
	for _, s := range []string{strings.TrimRight(padded, "="), strings.ToLower(padded)} {
		p, err := parseTOTP(s, "SHA256", 6, 30)
		if err != nil {
			t.Fatal(err)
		}
		if got, _ := p.code(now); got != want2 {
			t.Fatalf("base32 %q: %s, quer %s", s, got, want2)
		}
	}
}

func TestTotpInvalidos(t *testing.T) {
	const secret = "JBSWY3DPEHPK3PXP" // fictício
	cases := []struct {
		name           string
		secret, algo   string
		digits, period int
	}{
		{"algoritmo MD5", secret, "MD5", 6, 30},
		{"algoritmo SHA3", secret, "SHA3-256", 6, 30},
		{"5 dígitos", secret, "SHA1", 5, 30},
		{"9 dígitos", secret, "SHA1", 9, 30},
		{"0 dígitos", secret, "SHA1", 0, 30},
		{"período negativo", secret, "SHA1", 6, -30},
		{"período enorme", secret, "SHA1", 6, totpMaxPeriod + 1},
		{"base32 com 1", "JBSWY3DPEHPK3PX1", "SHA1", 6, 30},
		{"base32 com símbolo", "JBSWY3DP!HPK3PXP", "SHA1", 6, 30},
		{"base32 vazio", "   ", "SHA1", 6, 30},
		{"base32 só padding", "====", "SHA1", 6, 30},
		{"base32 com = no meio", "JBSW=Y3DPEHPK3PXP", "SHA1", 6, 30},
	}
	for _, c := range cases {
		p, err := parseTOTP(c.secret, c.algo, c.digits, c.period)
		if p != nil {
			t.Fatalf("%s: aceitou", c.name)
		}
		unitWantCode(t, err, codeTotpInvalid, c.name)
		if strings.Contains(err.Error(), c.secret) && strings.TrimSpace(c.secret) != "" {
			t.Fatalf("%s: segredo na mensagem: %v", c.name, err)
		}
	}
	// Vindos do segredo decifrado: tipos errados.
	for name, totp := range map[string]map[string]any{
		"sem secret_key":     {"algorithm": "SHA1", "digits": float64(6)},
		"dígitos fracionado": {"algorithm": "SHA1", "secret_key": secret, "digits": 6.5},
		"dígitos texto":      {"algorithm": "SHA1", "secret_key": secret, "digits": "6"},
		"período zero":       {"algorithm": "SHA1", "secret_key": secret, "digits": float64(6), "period": float64(0)},
		"período texto":      {"algorithm": "SHA1", "secret_key": secret, "digits": float64(6), "period": "30"},
	} {
		_, err := totpFromSecret(map[string]any{"totp": totp})
		unitWantCode(t, err, codeTotpInvalid, name)
	}
	if _, err := totpFromSecret(map[string]any{"password": "x"}); err == nil {
		t.Fatal("segredo sem totp aceito")
	}
	// Período null/ausente vale 30.
	p, err := totpFromSecret(map[string]any{"totp": map[string]any{"algorithm": "SHA1", "secret_key": secret, "digits": float64(6), "period": nil}})
	if err != nil || p.period != 30 {
		t.Fatalf("período null: %v", err)
	}
}

func TestTotpMascaradoEWipe(t *testing.T) {
	p, err := parseTOTP(b32(p4Seed1), "SHA1", 6, 30)
	if err != nil {
		t.Fatal(err)
	}
	for _, s := range []string{fmt.Sprint(p), fmt.Sprintf("%v %+v %#v %s", p, p, p, p)} {
		if strings.Contains(s, "49") || strings.Contains(s, p4Seed1) || strings.Contains(s, b32(p4Seed1)) {
			t.Fatalf("fmt vazou: %s", s)
		}
	}
	key := p.key
	p.wipe()
	for _, b := range key {
		if b != 0 {
			t.Fatal("wipe não zerou")
		}
	}
	if p.key != nil {
		t.Fatal("wipe não soltou a chave")
	}
	var nilP *totpParams
	nilP.wipe() // não pode quebrar
}
