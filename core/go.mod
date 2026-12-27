module passgestor/core

go 1.26.12

require github.com/passbolt/go-passbolt v0.8.5

require github.com/ProtonMail/gopenpgp/v3 v3.5.2

require github.com/ProtonMail/go-crypto v1.5.2 // indirect

require github.com/cloudflare/circl v1.6.5 // indirect

require github.com/google/go-querystring v1.2.0 // indirect

require github.com/google/uuid v1.6.0

require github.com/santhosh-tekuri/jsonschema/v6 v6.0.3 // indirect

require golang.org/x/crypto v0.62.0 // indirect

require golang.org/x/sys v0.51.0 // indirect

require (
	golang.org/x/mobile v0.0.0-20261210021432-8278c22f72ca // indirect
	golang.org/x/mod v0.44.0 // indirect
	golang.org/x/sync v0.25.0 // indirect
	golang.org/x/text v0.45.0 // indirect
	golang.org/x/tools v0.54.0 // indirect
)

tool (
	golang.org/x/mobile/cmd/gobind
	golang.org/x/mobile/cmd/gomobile
)
