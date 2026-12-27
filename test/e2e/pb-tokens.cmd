@echo off
rem PB_TOKENS: todos os links de ativação ativos do e-mail dado (Passbolt descartável).
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0pb-db.ps1" tokens %1
