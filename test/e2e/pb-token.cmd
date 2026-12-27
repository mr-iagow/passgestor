@echo off
rem PB_TOKENDB: imprime o link de ativação do e-mail dado (Passbolt descartável).
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0pb-db.ps1" token %1
