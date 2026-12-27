<?php
// Só para o Passbolt descartável (compose.mfa-off.yml): desliga o plugin de MFA.
return ['passbolt' => ['plugins' => ['multiFactorAuthentication' => ['enabled' => false]]]];
