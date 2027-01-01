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
; Quem fecha o programa é o [Code] abaixo, sempre por bem (nunca mata o programa no meio de uma gravação).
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

{ Os processos que rodam de dentro da pasta do programa. Nome vazio = todos. }
procedure Procurar(Nome: String; var Pids: TPids);
var
  Servico, Lista, Item: Variant;
  I, N: Integer;
  Raiz, Caminho, NomeDele: String;
begin
  SetArrayLength(Pids, 0);
  Raiz := Lowercase(AddBackslash(ExpandConstant('{app}')));
  try
    Servico := CreateOleObject('WbemScripting.SWbemLocator');
    Servico := Servico.ConnectServer('.', 'root\cimv2');
    Lista := Servico.ExecQuery('SELECT ProcessId, Name, ExecutablePath FROM Win32_Process WHERE ExecutablePath IS NOT NULL');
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

function Sumiram(Nome: String; Voltas: Integer): Boolean;
var
  Pids: TPids;
  I: Integer;
begin
  for I := 1 to Voltas do
  begin
    Procurar(Nome, Pids);
    if GetArrayLength(Pids) = 0 then
      break;
    Sleep(200);
  end;
  Procurar(Nome, Pids);
  Result := GetArrayLength(Pids) = 0;
end;

procedure Encerrar(Nome, Como: String);
var
  Pids: TPids;
  I, Codigo: Integer;
begin
  Procurar(Nome, Pids);
  for I := 0 to GetArrayLength(Pids) - 1 do
    Exec(ExpandConstant('{sys}\taskkill.exe'), '/PID ' + IntToStr(Pids[I]) + Como, '', SW_HIDE, ewWaitUntilTerminated, Codigo);
end;

{ Sem /F, taskkill é o mesmo que clicar no X: o programa termina a gravação em curso antes de sair. }
function FecharOPrograma: Boolean;
begin
  Encerrar('{#Exe}', '');
  Result := Sumiram('{#Exe}', 150);
  if not Result then
    exit;
  { A ponte sai sozinha quando o programa fecha. A que ficar para trás não guarda nada e pode ser encerrada. }
  if not Sumiram('ponte.exe', 25) then
    Encerrar('ponte.exe', ' /F');
  Result := Sumiram('', 25);
end;

function HaProgramaAberto: Boolean;
var
  Pids: TPids;
begin
  Procurar('', Pids);
  Result := GetArrayLength(Pids) > 0;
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
  else if not FecharOPrograma then
    Result := 'Não consegui fechar o Barber Flow. Feche a janela dele e abra o instalador de novo.';
end;

function InitializeUninstall: Boolean;
begin
  Result := True;
  if not HaProgramaAberto then
    exit;
  if SuppressibleMsgBox('O Barber Flow está aberto. Posso fechar para desinstalar?', mbConfirmation, MB_OKCANCEL, IDOK) <> IDOK then
    Result := False
  else if not FecharOPrograma then
  begin
    SuppressibleMsgBox('Não consegui fechar o Barber Flow. Feche a janela dele e tente de novo.', mbError, MB_OK, IDOK);
    Result := False;
  end;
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
