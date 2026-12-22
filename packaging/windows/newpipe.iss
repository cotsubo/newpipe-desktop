; The Windows installer (Inno Setup 6), made by build-windows.sh. It installs for the person who
; runs it, without administrator rights, so NewPipe can also update itself (windows/Updater.cs runs
; a newer one silently once NewPipe has closed). The library (%LOCALAPPDATA%\NewPipe Desktop) is
; not touched, also when NewPipe is uninstalled.
#ifndef Version
  #error Run build-windows.sh, which gives the version
#endif

[Setup]
AppId={{6E0B7C1E-3B0C-4C0B-9C39-5B1B0E4A7D52}
AppName=NewPipe
AppVersion={#Version}
AppVerName=NewPipe {#Version}
AppPublisher=NewPipe Desktop (unofficial)
AppPublisherURL=https://github.com/cotsubo/newpipe-desktop
VersionInfoVersion={#Version}
VersionInfoProductTextVersion={#Version}
PrivilegesRequired=lowest
DefaultDirName={autopf}\NewPipe
DisableProgramGroupPage=yes
DisableReadyPage=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
; Windows 10 1903, the first with .NET Framework 4.8
MinVersion=10.0.18362
; NewPipe is waited for (below) rather than closed
CloseApplications=no
SetupIconFile=packaging\icons\icon.ico
UninstallDisplayName=NewPipe
UninstallDisplayIcon={app}\NewPipe.exe
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
; every path here starts at the top of the repository
SourceDir=..\..
OutputDir=dist
OutputBaseFilename=NewPipe-{#Version}-windows-setup

[Tasks]
Name: desktopicon; Description: "{cm:CreateDesktopIcon}"; Flags: unchecked

[InstallDelete]
; an older version's Java, so nothing of it is mixed with the new one
Type: filesandordirs; Name: "{app}\runtime"

[Files]
Source: "build\windows\app\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "build\windows\MicrosoftEdgeWebview2Setup.exe"; DestDir: "{tmp}"; Flags: deleteafterinstall; Check: NeedsWebView2

[Icons]
Name: "{autoprograms}\NewPipe"; Filename: "{app}\NewPipe.exe"; AppUserModelID: "io.github.npdesktop.NewPipe"
Name: "{autodesktop}\NewPipe"; Filename: "{app}\NewPipe.exe"; AppUserModelID: "io.github.npdesktop.NewPipe"; Tasks: desktopicon

[Run]
Filename: "{tmp}\MicrosoftEdgeWebview2Setup.exe"; Parameters: "/silent /install"; StatusMsg: "Installing Microsoft WebView2..."; Check: NeedsWebView2
Filename: "{app}\NewPipe.exe"; Description: "{cm:LaunchProgram,NewPipe}"; Flags: nowait postinstall skipifsilent
; "Restart now" in NewPipe
Filename: "{app}\NewPipe.exe"; Flags: nowait; Check: WantsRelaunch

[Code]
const
  Running = 'Local\io.github.npdesktop.NewPipe.running';
  WebView2Client = 'Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}';

function NeedsWebView2: Boolean;
var
  V: String;
begin
  Result := not ((RegQueryStringValue(HKLM32, 'SOFTWARE\' + WebView2Client, 'pv', V) and (V <> '') and (V <> '0.0.0.0'))
    or (RegQueryStringValue(HKCU, 'Software\' + WebView2Client, 'pv', V) and (V <> '') and (V <> '0.0.0.0')));
end;

function WantsRelaunch: Boolean;
begin
  Result := WizardSilent and (ExpandConstant('{param:RELAUNCH|0}') = '1');
end;

{ An update starts this while NewPipe is closing: give it a minute. Otherwise ask. }
function NewPipeClosed(Silent: Boolean): Boolean;
var
  I: Integer;
begin
  if Silent then
  begin
    I := 0;
    while CheckForMutexes(Running) and (I < 300) do
    begin
      Sleep(200);
      I := I + 1;
    end;
    Result := not CheckForMutexes(Running);
    if not Result then
      Log('NewPipe is still open; nothing was changed');
  end
  else
  begin
    Result := True;
    while Result and CheckForMutexes(Running) do
      Result := MsgBox('NewPipe is open. Close it, then click OK.', mbInformation, MB_OKCANCEL) = IDOK;
  end;
end;

function InitializeSetup: Boolean;
begin
  Result := NewPipeClosed(WizardSilent);
end;

function InitializeUninstall: Boolean;
begin
  Result := NewPipeClosed(UninstallSilent);
end;
