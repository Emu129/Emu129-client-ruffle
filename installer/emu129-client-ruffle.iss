#ifndef AppVersion
  #define AppVersion "0.0.0"
#endif
; Adresse du serveur maison, en plus de 127.0.0.1.
#ifndef Serveur
  #define Serveur "127.0.0.1"
#endif

; --spoof-url : ouvert comme simple fichier, le client refuse de démarrer (« paramètres de sécurité du lecteur Flash »).
#define Arguments "--config ..\ruffle\config --save-directory ..\ruffle\sauvegardes --cache-directory ..\ruffle\cache --socket-allow 127.0.0.1:450 --socket-allow 127.0.0.1:5555 --socket-allow " + Serveur + ":450 --socket-allow " + Serveur + ":5555 --tcp-connections deny --filesystem-access-mode allow --letterbox on --width 1100 --height 860 --spoof-url http://127.0.0.1/client/loader.swf -PallowResize=true loader.swf"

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

[Icons]
Name: "{group}\Dofus Emu129 (Ruffle)"; Filename: "{app}\ruffle\ruffle.exe"; Parameters: "{#Arguments}"; WorkingDir: "{app}\client"
Name: "{userdesktop}\Dofus Emu129 (Ruffle)"; Filename: "{app}\ruffle\ruffle.exe"; Parameters: "{#Arguments}"; WorkingDir: "{app}\client"; Tasks: desktopicon

[Run]
Filename: "{app}\ruffle\ruffle.exe"; Parameters: "{#Arguments}"; WorkingDir: "{app}\client"; Description: "{cm:LaunchProgram,Dofus Emu129}"; Flags: nowait postinstall skipifsilent unchecked
