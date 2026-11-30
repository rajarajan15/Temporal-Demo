@echo off
rem Registers every search attribute on a running Temporal server. start-dev's --search-attribute flags
rem take effect only when the database is new, so an existing .tools\temporal-dev.db would miss later ones.
rem Safe to repeat: registering an attribute that exists changes nothing.
setlocal
cd /d "%~dp0..\.."
set "address=%~1"
if "%address%"=="" set "address=127.0.0.1:7233"
set /a tries=0
:retry
set "failed="
for %%n in (TenantId CardId CardType CardStatus RequestId Journey PendingActor CustomerRef) do (
    .tools\temporal\temporal.exe operator search-attribute create --name %%n --type Keyword --address %address% >nul 2>&1
    if errorlevel 1 set "failed=1"
)
if not defined failed (
    echo   Search attributes are registered
    exit /b 0
)
rem The port opens a moment before the server can answer.
set /a tries+=1
if %tries% geq 15 (
    echo   Search attributes could not be registered.
    exit /b 1
)
ping -n 3 127.0.0.1 >nul
goto retry
