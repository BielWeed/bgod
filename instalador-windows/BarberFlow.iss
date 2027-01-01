; Instalador do Barber Flow para Windows. Inno Setup 6 (gratuito). Monte sempre por montar-instalador.ps1.
;
; Instala só para quem está logado, sem pedir senha de administrador. O programa vai para
; %LOCALAPPDATA%\Programs\Barber Flow e os dados ficam FORA dele: instalar por cima e desinstalar não encostam neles.
; Os nomes marcados abaixo se repetem em computador/src/main/kotlin/plataforma/InstaladoNoWindows.kt (há teste).

#ifndef Imagem
  #error Monte com montar-instalador.ps1
#endif

#define Nome "Barber Flow"
#define Exe "Barber Flow.exe"
; Identidade permanente do programa no Windows. NUNCA trocar: é o que faz a versão nova substituir a velha.
#define Identidade "2674E5FF-DFA1-494E-890A-69A286C4BA44"
#define ChaveDeDesinstalar "Software\Microsoft\Windows\CurrentVersion\Uninstall\{" + Identidade + "}_is1"
#define ChaveDoInicio "Software\Microsoft\Windows\CurrentVersion\Run"
#define NomeNoInicio "BarberFlow"
; A ativação fica em outra pasta (BarberFlow-Ativacao), que este instalador nunca toca.
#define PastaDosDados "{localappdata}\BarberFlow"
#define ProdutoDoWhatsApp "9NKSQGP7F2NH"
#define PacoteDoWhatsApp "5319275A.WhatsAppDesktop_cv1g1gvanyjgm"
#define EventoDeFechar "Local\BarberFlowFechar"
; O programa espera a gravação em curso até 10 s e o banco até mais 10 s (há teste).
#define PrazoParaFecharMs 25000

[Setup]
AppId={{2674E5FF-DFA1-494E-890A-69A286C4BA44}
AppName={#Nome}
AppVersion={#Versao}
AppVerName={#Nome} {#Versao}
AppPublisher={#Nome}
VersionInfoVersion={#Versao}
DefaultDirName={autopf}\{#Nome}
DisableDirPage=yes
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
; Windows 10 versão 1903: o mínimo que o WhatsApp para Windows aceita.
MinVersion=10.0.18362
SetupIconFile=barberflow.ico
UninstallDisplayIcon={app}\{#Exe}
UninstallDisplayName={#Nome}
OutputBaseFilename={#Arquivo}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
; Quem fecha o programa é o [Code] abaixo, pedindo a ele (nunca mata o programa no meio de uma gravação).
CloseApplications=no

[Languages]
Name: "pt"; MessagesFile: "compiler:Languages\BrazilianPortuguese.isl"

[Tasks]
Name: "atalho"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"
; Desligada por padrão e oferecida só na primeira instalação: atualizar não religa o que a pessoa desligou.
Name: "abrircomowindows"; Description: "Abrir o Barber Flow junto com o Windows"; Flags: unchecked; Check: PrimeiraInstalacao

[InstallDelete]
; As bibliotecas mudam de nome a cada versão: sem isto as velhas se acumulam. Só onde o programa já estava.
Type: filesandordirs; Name: "{app}\app"; Check: JaEraOBarber
Type: filesandordirs; Name: "{app}\runtime"; Check: JaEraOBarber

[Files]
Source: "{#Imagem}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\{#Nome}"; Filename: "{app}\{#Exe}"
Name: "{autodesktop}\{#Nome}"; Filename: "{app}\{#Exe}"; Tasks: atalho

[Registry]
Root: HKCU; Subkey: "{#ChaveDoInicio}"; ValueType: string; ValueName: "{#NomeNoInicio}"; ValueData: """{app}\{#Exe}"""; Tasks: abrircomowindows

[Run]
; Só abre a página oficial, depois de tudo instalado: se a Store falhar, o Barber Flow já está no computador.
Filename: "ms-windows-store://pdp/?ProductId={#ProdutoDoWhatsApp}"; Description: "Instalar o WhatsApp (abre a Microsoft Store; clique em Obter)"; Flags: shellexec nowait postinstall skipifsilent; Check: FaltaWhatsApp
Filename: "{app}\{#Exe}"; Description: "{cm:LaunchProgram,{#Nome}}"; Flags: nowait postinstall skipifsilent

[Code]
type
  TPids = array of Integer;

var
  Pagina: TOutputProgressWizardPage;
  Wmi: Variant;
  WmiLigado: Boolean;

function WinOpenEvent(Acesso: Cardinal; Herdar: Integer; Nome: String): Cardinal; external 'OpenEventW@kernel32.dll stdcall';
function WinSetEvent(Evento: Cardinal): Integer; external 'SetEvent@kernel32.dll stdcall';
function WinResetEvent(Evento: Cardinal): Integer; external 'ResetEvent@kernel32.dll stdcall';
function WinCloseHandle(Objeto: Cardinal): Integer; external 'CloseHandle@kernel32.dll stdcall';
function WinTickCount: Cardinal; external 'GetTickCount@kernel32.dll stdcall';

function GetPackagesByPackageFamily(Familia: String; var Quantos: Cardinal; Nomes: Cardinal; var Tamanho: Cardinal;
  Texto: Cardinal): Integer;
  external 'GetPackagesByPackageFamily@kernel32.dll stdcall delayload';

{ Verdadeiro só quando o Windows respondeu que não há WhatsApp. Na dúvida, não oferece nada. }
function FaltaWhatsApp: Boolean;
var
  Quantos, Tamanho: Cardinal;
begin
  Result := False;
  try
    Quantos := 0;
    Tamanho := 0;
    Result := (GetPackagesByPackageFamily('{#PacoteDoWhatsApp}', Quantos, 0, Tamanho, 0) = 0) and (Quantos = 0);
  except
    Log('Nao deu para saber se o WhatsApp esta instalado.');
  end;
end;

function PrimeiraInstalacao: Boolean;
begin
  Result := not RegKeyExists(HKEY_CURRENT_USER, '{#ChaveDeDesinstalar}');
end;

function JaEraOBarber: Boolean;
begin
  Result := FileExists(ExpandConstant('{app}\{#Exe}'));
end;

{ Os processos do programa que rodam de dentro da pasta dele. Nome vazio = o programa e a ponte. }
procedure Procurar(Nome: String; var Pids: TPids);
var
  Lista, Item: Variant;
  I, N: Integer;
  Raiz, Caminho, NomeDele: String;
begin
  SetArrayLength(Pids, 0);
  Raiz := Lowercase(AddBackslash(ExpandConstant('{app}')));
  try
    if not WmiLigado then
    begin
      Wmi := CreateOleObject('WbemScripting.SWbemLocator');
      Wmi := Wmi.ConnectServer('.', 'root\cimv2');
      WmiLigado := True;
    end;
    Lista := Wmi.ExecQuery('SELECT ProcessId, Name, ExecutablePath FROM Win32_Process ' +
      'WHERE ExecutablePath IS NOT NULL AND (Name = "{#Exe}" OR Name = "ponte.exe")');
    for I := 0 to Lista.Count - 1 do
    begin
      Item := Lista.ItemIndex(I);
      Caminho := Item.ExecutablePath;
      NomeDele := Item.Name;
      if (Pos(Raiz, Lowercase(Caminho)) = 1) and ((Nome = '') or (CompareText(Nome, NomeDele) = 0)) then
      begin
        N := GetArrayLength(Pids);
        SetArrayLength(Pids, N + 1);
        Pids[N] := Item.ProcessId;
      end;
    end;
  except
    Log('Nao deu para listar os programas abertos: ' + GetExceptionMessage);
  end;
end;

{ Espera os processos com este nome saírem. O prazo é pelo relógio: cada consulta ao Windows pode levar segundos. }
function Sumiram(Nome: String; PrazoMs: Cardinal; Barra: Boolean): Boolean;
var
  Pids: TPids;
  Inicio, Passado: Cardinal;
begin
  Inicio := WinTickCount;
  repeat
    Procurar(Nome, Pids);
    Result := GetArrayLength(Pids) = 0;
    Passado := WinTickCount - Inicio;
    if Result or (Passado >= PrazoMs) then
      exit;
    if Barra then
      Pagina.SetProgress(Passado, PrazoMs);
    Sleep(300);
  until False;
end;

{ Só a ponte: ela não guarda dado nenhum e sai sozinha quando o programa fecha. A que ficar para trás é encerrada. }
procedure EncerrarAPonte;
var
  Pids: TPids;
  I, Codigo: Integer;
begin
  Procurar('ponte.exe', Pids);
  for I := 0 to GetArrayLength(Pids) - 1 do
    Exec(ExpandConstant('{sys}\taskkill.exe'), '/F /PID ' + IntToStr(Pids[I]), '', SW_HIDE, ewWaitUntilTerminated, Codigo);
end;

{ Pede ao programa, por um evento que ele escuta, para fazer o mesmo que no X. NUNCA usar taskkill no programa: o }
{ "fechar" dele chega à janela invisível do lançador, que então mata o Java à força. }
function FecharOPrograma(Barra: Boolean): Boolean;
var
  Evento: Cardinal;
  Pids: TPids;
begin
  Procurar('{#Exe}', Pids);
  if GetArrayLength(Pids) > 0 then
  begin
    Evento := WinOpenEvent(2, 0, '{#EventoDeFechar}');
    if Evento = 0 then
    begin
      Log('O programa aberto nao escuta o pedido de fechar.');
      Result := False;
      exit;
    end;
    WinSetEvent(Evento);
    if Barra then
      Pagina.Show;
    try
      Result := Sumiram('{#Exe}', {#PrazoParaFecharMs}, Barra);
    finally
      WinResetEvent(Evento);
      WinCloseHandle(Evento);
      if Barra then
        Pagina.Hide;
    end;
    if not Result then
      exit;
  end;
  if not Sumiram('ponte.exe', 3000, False) then
    EncerrarAPonte;
  Result := Sumiram('ponte.exe', 5000, False);
end;

{ Fecha, ou pede à pessoa. Falso = continua aberto. Na instalação silenciosa a resposta é "Cancelar": sem laço. }
function GarantirFechado(Barra: Boolean): Boolean;
begin
  while not FecharOPrograma(Barra) do
    if SuppressibleMsgBox('O Barber Flow continua aberto. Feche a janela dele e clique em Repetir.', mbError,
      MB_RETRYCANCEL, IDCANCEL) <> IDRETRY then
    begin
      Result := False;
      exit;
    end;
  Result := True;
end;

function HaProgramaAberto: Boolean;
var
  Pids: TPids;
begin
  Procurar('', Pids);
  Result := GetArrayLength(Pids) > 0;
end;

procedure InitializeWizard;
begin
  Pagina := CreateOutputProgressPage('Fechando o Barber Flow', 'Esperando o programa salvar e fechar (no máximo 25 segundos).');
end;

{ Versão mais velha por cima da mais nova poderia não abrir o banco: recusa antes de mexer em qualquer coisa. }
function InitializeSetup: Boolean;
var
  Instalada: String;
  Velha, Nova: Int64;
begin
  Result := True;
  if RegQueryStringValue(HKEY_CURRENT_USER, '{#ChaveDeDesinstalar}', 'DisplayVersion', Instalada) then
    if StrToVersion(Instalada, Velha) and StrToVersion('{#Versao}', Nova) then
      if ComparePackedVersion(Velha, Nova) > 0 then
      begin
        SuppressibleMsgBox('Este computador já tem uma versão mais nova do Barber Flow (' + Instalada + '). Nada foi mudado.',
          mbError, MB_OK, IDOK);
        Result := False;
      end;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := '';
  if not HaProgramaAberto then
    exit;
  if SuppressibleMsgBox('O Barber Flow está aberto. Posso fechar para continuar?', mbConfirmation, MB_OKCANCEL, IDOK) <> IDOK then
    Result := 'Feche o Barber Flow e abra o instalador de novo.'
  else if not GarantirFechado(not WizardSilent) then
    Result := 'O Barber Flow continua aberto. Feche a janela dele e abra o instalador de novo.';
end;

function InitializeUninstall: Boolean;
begin
  Result := True;
  if not HaProgramaAberto then
    exit;
  if SuppressibleMsgBox('O Barber Flow está aberto. Posso fechar para desinstalar? Pode levar até 25 segundos.',
    mbConfirmation, MB_OKCANCEL, IDOK) <> IDOK then
    Result := False
  else
    Result := GarantirFechado(False);
end;

{ Os dados só saem com um "Sim" clicado pela pessoa. Desinstalação automática (silenciosa) nunca apaga. }
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  Dados: String;
begin
  if CurUninstallStep = usUninstall then
    RegDeleteValue(HKEY_CURRENT_USER, '{#ChaveDoInicio}', '{#NomeNoInicio}');
  if (CurUninstallStep = usPostUninstall) and not UninstallSilent then
  begin
    Dados := ExpandConstant('{#PastaDosDados}');
    if DirExists(Dados) then
      if MsgBox('Apagar também os dados da barbearia (agenda, clientes e serviços)?' + #13#10 + #13#10 +
        'Se apagar, não dá para desfazer. Se não apagar, eles continuam guardados neste computador.',
        mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES then
        DelTree(Dados, True, True, True);
  end;
end;
