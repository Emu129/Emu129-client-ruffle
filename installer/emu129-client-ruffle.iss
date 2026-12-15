#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif
; Serveur maison, en plus de 127.0.0.1 : adresse directe, ou https:// à travers le relais.
#ifndef Serveur
  #define Serveur "127.0.0.1"
#endif
#if Copy(Serveur, 1, 4) == "http"
  #define Programme "{app}\relais\bin\javaw.exe"
  #define Relais "-m relais/relais.Relais " + Serveur + " ..\ruffle\ruffle.exe "
  #define Direct "127.0.0.1"
#else
  #define Programme "{app}\ruffle\ruffle.exe"
  #define Relais ""
  #define Direct Serveur
#endif

; --spoof-url : ouvert comme simple fichier, le client refuse de démarrer (« paramètres de sécurité du lecteur Flash »).
#define Arguments Relais + "--config ..\ruffle\config --save-directory ..\ruffle\sauvegardes --cache-directory ..\ruffle\cache --socket-allow 127.0.0.1:450 --socket-allow 127.0.0.1:5555 --socket-allow 127.0.0.1:14500 --socket-allow 127.0.0.1:15555 --socket-allow " + Direct + ":450 --socket-allow " + Direct + ":5555 --tcp-connections deny --filesystem-access-mode allow --letterbox on --width 1100 --height 860 --spoof-url http://127.0.0.1/client/loader.swf -PallowResize=true loader.swf"

[Setup]
AppId={{0C0C3E5B-6E0F-4B7E-8C0D-1E29A1290130}
AppName=Dofus Emu129 (Ruffle)
AppVersion={#AppVersion}
AppPublisher=Emu129
; Installation par utilisateur : aucun droit administrateur, et Ruffle peut écrire ses sauvegardes dans son dossier.
PrivilegesRequired=lowest
DefaultDirName={localappdata}\Emu129\Client-Ruffle
DisableProgramGroupPage=yes
DefaultGroupName=Emu129
OutputDir=..\dist
OutputBaseFilename=Emu129-Client-Ruffle-Setup-{#AppVersion}
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
UninstallDisplayIcon={app}\ruffle\ruffle.exe

[Languages]
Name: "fr"; MessagesFile: "compiler:Languages\French.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"

[Files]
Source: "..\dist\client\*"; DestDir: "{app}\client"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\dist\ruffle\*"; DestDir: "{app}\ruffle"; Excludes: "setup.msi"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\dist\relais\*"; DestDir: "{app}\relais"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\Dofus Emu129 (Ruffle)"; Filename: "{#Programme}"; IconFilename: "{app}\ruffle\ruffle.exe"; Parameters: "{#Arguments}"; WorkingDir: "{app}\client"
Name: "{userdesktop}\Dofus Emu129 (Ruffle)"; Filename: "{#Programme}"; IconFilename: "{app}\ruffle\ruffle.exe"; Parameters: "{#Arguments}"; WorkingDir: "{app}\client"; Tasks: desktopicon

[Run]
Filename: "{#Programme}"; Parameters: "{#Arguments}"; WorkingDir: "{app}\client"; Description: "{cm:LaunchProgram,Dofus Emu129}"; Flags: nowait postinstall skipifsilent unchecked
