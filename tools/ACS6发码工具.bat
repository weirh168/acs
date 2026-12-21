@echo off
setlocal
set "GUI=%~dp0acs6_license_gui.pyw"
where pythonw >nul 2>nul
if %errorlevel%==0 (
    start "" pythonw "%GUI%"
) else (
    start "" python "%GUI%"
)
endlocal
