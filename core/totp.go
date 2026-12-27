package core

// TOTP RFC 6238 / HOTP RFC 4226 próprio (contrato 8.2). O helper.GenerateOTPCode
// da go-passbolt v0.8.5 só gera SHA1, 6 dígitos e 30 s.

import (
	"crypto/hmac"
	"crypto/sha1"
	"crypto/sha256"
	"crypto/sha512"
	"encoding/base32"
	"encoding/binary"
	"hash"
	"strings"
	"time"
)

const (
	totpDefaultPeriod = 30
	totpMaxPeriod     = 24 * 60 * 60 // limite de sanidade: um dia
)

// totpParams guarda o segredo TOTP já decodificado. Nunca sai do núcleo:
// String/GoString mascarados e nenhum campo exportado (json não o serializa).
type totpParams struct {
	key    []byte
	algo   string // SHA1 | SHA256 | SHA512
	digits int
	period int
}

func (p *totpParams) String() string   { return "totp{***}" }
func (p *totpParams) GoString() string { return "totp{***}" }

// wipe zera o segredo decodificado.
func (p *totpParams) wipe() {
	if p == nil {
		return
	}
	for i := range p.key {
		p.key[i] = 0
	}
	p.key = nil
}

// parseTOTP valida os parâmetros do item. Algoritmo vazio vale SHA1 e período
// zero/ausente vale 30 (padrão do otpauth). Erros: TOTP_INVALID, sem o segredo
// na mensagem.
func parseTOTP(secret, algorithm string, digits, period int) (*totpParams, error) {
	algo := strings.ToUpper(strings.ReplaceAll(strings.TrimSpace(algorithm), "-", ""))
	switch algo {
	case "":
		algo = "SHA1"
	case "SHA1", "SHA256", "SHA512":
	default:
		return nil, fail(codeTotpInvalid, "algoritmo TOTP não suportado")
	}
	if digits < 6 || digits > 8 {
		return nil, fail(codeTotpInvalid, "número de dígitos TOTP fora de 6 a 8")
	}
	if period == 0 {
		period = totpDefaultPeriod
	}
	if period < 0 || period > totpMaxPeriod {
		return nil, fail(codeTotpInvalid, "período TOTP inválido")
	}
	key, ok := decodeBase32Secret(secret)
	if !ok {
		return nil, fail(codeTotpInvalid, "segredo TOTP não é base32 válido")
	}
	return &totpParams{key: key, algo: algo, digits: digits, period: period}, nil
}

// decodeBase32Secret aceita minúsculas, espaços e com ou sem '='.
func decodeBase32Secret(s string) ([]byte, bool) {
	var b strings.Builder
	for _, r := range s {
		switch {
		case r == ' ' || r == '\t' || r == '\n' || r == '\r':
		case r >= 'a' && r <= 'z':
			b.WriteRune(r - 'a' + 'A')
		default:
			b.WriteRune(r)
		}
	}
	clean := strings.TrimRight(b.String(), "=")
	if clean == "" {
		return nil, false
	}
	key, err := base32.StdEncoding.WithPadding(base32.NoPadding).DecodeString(clean)
	if err != nil || len(key) == 0 {
		return nil, false
	}
	return key, true
}

func (p *totpParams) hashFunc() func() hash.Hash {
	switch p.algo {
	case "SHA256":
		return sha256.New
	case "SHA512":
		return sha512.New
	default:
		return sha1.New
	}
}

// code devolve o código no instante t e quantos segundos faltam para trocar
// (1 a period).
func (p *totpParams) code(t time.Time) (string, int) {
	unix := t.Unix()
	period := int64(p.period)
	counter := unix / period
	elapsed := unix % period
	if unix < 0 { // antes de 1970: arredonda para baixo
		if elapsed != 0 {
			counter--
			elapsed += period
		}
	}
	return hotp(p.key, uint64(counter), p.hashFunc(), p.digits), int(period - elapsed)
}

// hotp é o RFC 4226 (truncamento dinâmico) com o hash escolhido.
func hotp(key []byte, counter uint64, h func() hash.Hash, digits int) string {
	var msg [8]byte
	binary.BigEndian.PutUint64(msg[:], counter)
	mac := hmac.New(h, key)
	mac.Write(msg[:])
	sum := mac.Sum(nil)
	off := sum[len(sum)-1] & 0x0f
	v := (uint32(sum[off])&0x7f)<<24 | uint32(sum[off+1])<<16 | uint32(sum[off+2])<<8 | uint32(sum[off+3])
	mod := uint32(1)
	for i := 0; i < digits; i++ {
		mod *= 10
	}
	n := v % mod
	out := make([]byte, digits)
	for i := digits - 1; i >= 0; i-- {
		out[i] = byte('0' + n%10)
		n /= 10
	}
	return string(out)
}
