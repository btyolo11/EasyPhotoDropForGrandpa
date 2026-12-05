#ifndef AppVersion
  #define AppVersion "0.2.0"
#endif

[Setup]
AppId={{0445F444-A493-4578-AEAB-D039C86ABE80}
AppName=EasyPhotoDropForGrandpa
AppVersion={#AppVersion}
DefaultDirName={localappdata}\Programs\PhotoDrop
DefaultGroupName=EasyPhotoDropForGrandpa
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=..\dist
OutputBaseFilename=PhotoDrop-Setup
SetupIconFile=PhotoDrop.ico
UninstallDisplayIcon={app}\PhotoDrop.exe
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes

[Languages]
Name: "french"; MessagesFile: "compiler:Languages\French.isl"

[Files]
Source: "..\dist\windows\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\EasyPhotoDropForGrandpa"; Filename: "{app}\PhotoDrop.exe"

[InstallDelete]
; Raccourci de l'ancien nom
Type: files; Name: "{autoprograms}\PhotoDrop.lnk"

[Code]
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usUninstall then
    RegDeleteValue(HKEY_CURRENT_USER, 'Software\Microsoft\Windows\CurrentVersion\Run', 'PhotoDrop');
end;

[Run]
Filename: "{app}\PhotoDrop.exe"; Description: "Ouvrir EasyPhotoDropForGrandpa"; Flags: nowait postinstall skipifsilent
