#ifndef AppVersion
  #define AppVersion "0.2.0"
#endif

[Setup]
AppId={{0445F444-A493-4578-AEAB-D039C86ABE80}
AppName=PhotoDrop
AppVersion={#AppVersion}
DefaultDirName={localappdata}\Programs\PhotoDrop
DefaultGroupName=PhotoDrop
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
Name: "{autoprograms}\PhotoDrop"; Filename: "{app}\PhotoDrop.exe"

[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: none; ValueName: "PhotoDrop"; Flags: uninsdeletevalue

[Run]
Filename: "{app}\PhotoDrop.exe"; Description: "Ouvrir PhotoDrop"; Flags: nowait postinstall skipifsilent
