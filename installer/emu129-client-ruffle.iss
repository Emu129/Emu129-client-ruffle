#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif
; Serveur maison, en plus de 127.0.0.1 : adresse directe, ou https:// à travers le relais.
#ifndef Server
  #define Server "127.0.0.1"
#endif
#if Copy(Server, 1, 4) == "http"
  #define Program "{app}\relay\bin\javaw.exe"
  #define Relay "-m relay/relay.Relay " + Server + " ..\ruffle\Dofus.exe "
  #define Direct "127.0.0.1"
#else
  #define Program "{app}\ruffle\Dofus.exe"
  #define Relay ""
  #define Direct Server
#endif

; --spoof-url : ouvert comme simple fichier, le client refuse de démarrer (« paramètres de sécurité du lecteur Flash »).
#define Arguments Relay + "--config ..\ruffle\config --save-directory ..\ruffle\saves --cache-directory ..\ruffle\cache --socket-allow 127.0.0.1:450 --socket-allow 127.0.0.1:5555 --socket-allow 127.0.0.1:14500 --socket-allow 127.0.0.1:15555 --socket-allow " + Direct + ":450 --socket-allow " + Direct + ":5555 --tcp-connections deny --filesystem-access-mode allow --no-gui --letterbox on --width 1100 --height 860 --spoof-url http://127.0.0.1/client/loader.swf -PallowResize=true loader.swf"

[Setup]
AppId={{0C0C3E5B-6E0F-4B7E-8C0D-1E29A1290130}
AppName=Dofus
AppVersion={#AppVersion}
AppPublisher=Emu129
; Installation par utilisateur : aucun droit administrateur, et Ruffle peut écrire ses sauvegardes dans son dossier.
PrivilegesRequired=lowest
DefaultDirName={localappdata}\Emu129\Client-Ruffle
DisableProgramGroupPage=yes
DefaultGroupName=Emu129
OutputDir=..\dist
OutputBaseFilename=Dofus-Setup-{#AppVersion}
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
SetupIconFile=..\dist\icons\dofus.ico
ArchitecturesAllowed=x64compatible
UninstallDisplayIcon={app}\ruffle\Dofus.exe

[Languages]
Name: "fr"; MessagesFile: "compiler:Languages\French.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"

[Files]
Source: "..\dist\client\*"; DestDir: "{app}\client"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\dist\ruffle\*"; DestDir: "{app}\ruffle"; Excludes: "setup.msi"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\dist\relay\*"; DestDir: "{app}\relay"; Flags: ignoreversion recursesubdirs createallsubdirs

; Anciens noms des versions 1.0.x.
[InstallDelete]
Type: files; Name: "{app}\ruffle\ruffle.exe"
Type: files; Name: "{group}\Dofus Emu129 (Ruffle).lnk"
Type: files; Name: "{userdesktop}\Dofus Emu129 (Ruffle).lnk"
Type: filesandordirs; Name: "{app}\relais"
Type: files; Name: "{app}\client\serveur.txt"

[Icons]
Name: "{group}\Dofus"; Filename: "{#Program}"; IconFilename: "{app}\ruffle\Dofus.exe"; Parameters: "{#Arguments}"; WorkingDir: "{app}\client"
Name: "{userdesktop}\Dofus"; Filename: "{#Program}"; IconFilename: "{app}\ruffle\Dofus.exe"; Parameters: "{#Arguments}"; WorkingDir: "{app}\client"; Tasks: desktopicon

[Code]
// Versions 1.0.x : les sauvegardes étaient dans « sauvegardes ».
procedure CurStepChanged(CurStep: TSetupStep);
var
  OldSaves, NewSaves: String;
begin
  OldSaves := ExpandConstant('{app}\ruffle\sauvegardes');
  NewSaves := ExpandConstant('{app}\ruffle\saves');
  if (CurStep = ssInstall) and DirExists(OldSaves) and not DirExists(NewSaves) then
    RenameFile(OldSaves, NewSaves);
end;

[Run]
Filename: "{#Program}"; Parameters: "{#Arguments}"; WorkingDir: "{app}\client"; Description: "{cm:LaunchProgram,Dofus}"; Flags: nowait postinstall skipifsilent unchecked
