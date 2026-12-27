@echo off
rem PB_MAILQ: lista a fila de e-mail (email_queue) do e-mail dado (Passbolt descartável).
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0pb-db.ps1" mail %1
