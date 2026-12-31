; Movies Streaming's Windows setup: for the one who installs it, no administrator needed.
; Into %LOCALAPPDATA%\Programs\Movies Streaming, where the app can also put its own updates.
; Built on a Mac by tools/windows-setup.sh:  makensis -DVERSION=... -DAPPDIR=... -DOUT=... setup.nsi
Unicode true
!include "MUI2.nsh"

Name "Movies Streaming"
OutFile "${OUT}"
RequestExecutionLevel user
InstallDir "$LOCALAPPDATA\Programs\Movies Streaming"
InstallDirRegKey HKCU "Software\Movies Streaming" "InstallDir"
SetCompressor /SOLID lzma
BrandingText "Movies Streaming ${VERSION}"
VIProductVersion "${NUMERIC}.0"
VIAddVersionKey "ProductName" "Movies Streaming"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "FileDescription" "Movies Streaming setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" "GPL-3.0"

!define MUI_ICON "${ICON}"
!define MUI_UNICON "${ICON}"
!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\Movies Streaming.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Open Movies Streaming"

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Section "Movies Streaming" Main
  SectionIn RO
  ; One open copy would hold its files: it is asked to close first.
  nsExec::Exec 'taskkill /IM Movies Streaming.exe'
  Sleep 800
  SetOutPath "$INSTDIR"
  File /r "${APPDIR}\*"
  WriteUninstaller "$INSTDIR\Uninstall Movies Streaming.exe"
  CreateShortcut "$SMPROGRAMS\Movies Streaming.lnk" "$INSTDIR\Movies Streaming.exe"
  WriteRegStr HKCU "Software\Movies Streaming" "InstallDir" "$INSTDIR"
  !define UNINST "Software\Microsoft\Windows\CurrentVersion\Uninstall\Movies Streaming"
  WriteRegStr HKCU "${UNINST}" "DisplayName" "Movies Streaming"
  WriteRegStr HKCU "${UNINST}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINST}" "Publisher" "Latrixz"
  WriteRegStr HKCU "${UNINST}" "URLInfoAbout" "https://github.com/Latrixz/moviesstreaming"
  WriteRegStr HKCU "${UNINST}" "HelpLink" "https://t.me/moviesstreaming"
  WriteRegStr HKCU "${UNINST}" "DisplayIcon" "$INSTDIR\Movies Streaming.exe"
  WriteRegStr HKCU "${UNINST}" "UninstallString" '"$INSTDIR\Uninstall Movies Streaming.exe"'
  WriteRegDWORD HKCU "${UNINST}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINST}" "NoRepair" 1
SectionEnd

Section "Shortcut on the desktop" Desk
  CreateShortcut "$DESKTOP\Movies Streaming.lnk" "$INSTDIR\Movies Streaming.exe"
SectionEnd

Section "Uninstall"
  nsExec::Exec 'taskkill /IM Movies Streaming.exe'
  Sleep 800
  Delete "$SMPROGRAMS\Movies Streaming.lnk"
  Delete "$DESKTOP\Movies Streaming.lnk"
  ; Only what setup put there: the folder may have been chosen with other things in it.
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  Delete "$INSTDIR\Movies Streaming.exe"
  Delete "$INSTDIR\Uninstall Movies Streaming.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\Movies Streaming"
  DeleteRegKey HKCU "Software\Movies Streaming"
  DeleteRegKey HKCU "Software\Classes\moviesstreaming"
SectionEnd
