Unicode true
Name "MirrorLink"
OutFile "dist\MirrorLink-Setup.exe"
InstallDir "$PROGRAMFILES64\MirrorLink Offline"
RequestExecutionLevel admin
SetCompressor /SOLID lzma
!include "MUI2.nsh"
!define KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\MirrorLinkOffline"
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_FUNCTION Start
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

; through Explorer, so the program starts with normal rights and not the installer's
Function Start
  Exec '"$WINDIR\explorer.exe" "$INSTDIR\MirrorLink.exe"'
FunctionEnd

; an automatic update runs silently: start the new version when it is done
Function .onInstSuccess
  IfSilent 0 +2
  Exec '"$WINDIR\explorer.exe" "$INSTDIR\MirrorLink.exe"'
FunctionEnd

Section
  SetOutPath "$INSTDIR"
  ; close a running copy so it can be replaced
  nsExec::Exec 'taskkill /F /IM MirrorLink.exe'
  File "dist\MirrorLink.exe"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  SetShellVarContext all
  ; shortcuts from earlier versions
  Delete "$SMPROGRAMS\MirrorLink Offline.lnk"
  Delete "$DESKTOP\MirrorLink Offline.lnk"
  CreateShortcut "$SMPROGRAMS\MirrorLink.lnk" "$INSTDIR\MirrorLink.exe"
  CreateShortcut "$DESKTOP\MirrorLink.lnk" "$INSTDIR\MirrorLink.exe"
  ; let devices on the same local network reach it, and nothing from farther away
  nsExec::Exec 'netsh advfirewall firewall delete rule name="MirrorLink Offline"'
  ; and remove any "block" rule Windows made for it earlier, which would win over ours
  nsExec::Exec 'netsh advfirewall firewall delete rule name=all program="$INSTDIR\MirrorLink.exe"'
  nsExec::Exec 'netsh advfirewall firewall add rule name="MirrorLink Offline" dir=in action=allow program="$INSTDIR\MirrorLink.exe" enable=yes profile=any remoteip=localsubnet'
  WriteRegStr HKLM "${KEY}" "DisplayName" "MirrorLink"
  WriteRegStr HKLM "${KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKLM "${KEY}" "DisplayVersion" "${VERSION}"
SectionEnd

Section "Uninstall"
  nsExec::Exec 'taskkill /F /IM MirrorLink.exe'
  nsExec::Exec 'netsh advfirewall firewall delete rule name="MirrorLink Offline"'
  SetShellVarContext all
  Delete "$SMPROGRAMS\MirrorLink.lnk"
  Delete "$DESKTOP\MirrorLink.lnk"
  Delete "$INSTDIR\MirrorLink.exe"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKLM "${KEY}"
SectionEnd
