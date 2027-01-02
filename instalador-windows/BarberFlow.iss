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
; As cópias de segurança (CopiaDeSeguranca.kt, há teste) nunca são apagadas, nem com o "Sim" do desinstalador.
#define PastaDasCopias "copias"
; Começo do nome que "Fazer cópia" sugere (e que vem do celular): arquivo assim fica, onde quer que esteja na pasta.
#define NomeDaCopia "barber-flow-dados"
; Menos que isto livre e a instalação nem começa: parar no meio deixa o programa sem abrir.
#define EspacoLivreMinimoMB 500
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
; Cancelar no meio, depois de apagadas as bibliotecas velhas, deixaria o programa sem abrir.
AllowCancelDuringInstall=no

[Languages]
Name: "pt"; MessagesFile: "compiler:Languages\BrazilianPortuguese.isl"

[Messages]
; É a única frase que o Inno Setup mostra tanto para Windows antigo (MinVersion) quanto para 32 bits e ARM sem emulação
; (ArchitecturesAllowed). O modo S barra o instalador antes de ele abrir: ali quem fala é o próprio Windows.
pt.WindowsVersionNotSupported=O Barber Flow precisa do Windows 10 de 64 bits, versão 1903 ou mais nova, ou do Windows 11. Este computador não tem isso. Nada foi instalado.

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
; O botão "Testar os avisos" registra o nome do Barber (ponte.exe) para mandar o aviso de teste: sai junto na desinstalação.
Root: HKCU; Subkey: "Software\Classes\AppUserModelId\BarberFlow.Avisos"; Flags: dontcreatekey uninsdeletekey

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
function WinCreateFile(Nome: String; Acesso, Compartilha, Seguranca, Criacao, Atributos, Modelo: Cardinal): Integer;
  external 'CreateFileW@kernel32.dll stdcall';
function WinGetFileAttributes(Nome: String): Integer; external 'GetFileAttributesW@kernel32.dll stdcall';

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

function Programa: String;
begin
  Result := ExpandConstant('{app}\{#Exe}');
end;

function Ponte: String;
begin
  Result := ExpandConstant('{app}\app\resources\ponte.exe');
end;

{ Segunda prova de que está aberto, porque a consulta ao Windows pode falhar e devolver vazio: arquivo que existe e não }
{ abre para escrita exclusiva está em uso. Programa rodando nunca abre. }
function Preso(Arquivo: String): Boolean;
var
  Aberto: Integer;
begin
  Result := False;
  if not FileExists(Arquivo) then
    exit;
  Aberto := WinCreateFile(Arquivo, $40000000, 0, 0, 3, $80, 0);
  if Aberto = -1 then
    Result := True
  else
    WinCloseHandle(Aberto);
end;

{ Espera o processo sair da consulta E o arquivo ficar livre. O prazo é pelo relógio: cada consulta pode levar segundos. }
function Sumiram(Nome, Arquivo: String; PrazoMs: Cardinal; Barra: Boolean): Boolean;
var
  Pids: TPids;
  Inicio, Passado: Cardinal;
begin
  Inicio := WinTickCount;
  repeat
    Procurar(Nome, Pids);
    Result := (GetArrayLength(Pids) = 0) and not Preso(Arquivo);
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
begin
  if not Sumiram('{#Exe}', Programa, 0, False) then
  begin
    Evento := WinOpenEvent(2, 0, '{#EventoDeFechar}');
    if Evento = 0 then
    begin
      { Ninguém escutando: programa ainda abrindo, ou o arquivo em uso só por um instante (antivírus). Espera um pouco. }
      Log('O programa em uso nao escuta o pedido de fechar.');
      Result := Sumiram('{#Exe}', Programa, 5000, False);
    end
    else
    begin
      WinSetEvent(Evento);
      if Barra then
        Pagina.Show;
      try
        Result := Sumiram('{#Exe}', Programa, {#PrazoParaFecharMs}, Barra);
      finally
        WinResetEvent(Evento);
        WinCloseHandle(Evento);
        if Barra then
          Pagina.Hide;
      end;
    end;
    if not Result then
      exit;
  end;
  if not Sumiram('ponte.exe', Ponte, 3000, False) then
    EncerrarAPonte;
  Result := Sumiram('ponte.exe', Ponte, 5000, False);
end;

{ Fecha, ou pede à pessoa. Falso = continua aberto. Na instalação silenciosa a resposta é "Cancelar": sem laço. }
function GarantirFechado(Barra: Boolean): Boolean;
begin
  while not FecharOPrograma(Barra) do
    if SuppressibleMsgBox('O Barber Flow ainda está aberto. Se ele estiver salvando ou restaurando uma cópia, espere. ' +
      'Se a janela continuar aberta, feche e clique em Repetir.', mbError, MB_RETRYCANCEL, IDCANCEL) <> IDRETRY then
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
  Result := (GetArrayLength(Pids) > 0) or Preso(Programa) or Preso(Ponte);
end;

{ Os parâmetros /ENSAIO... só existem no instalador de ensaio, para a prova do CI: o do cliente não tem este código. }
function FaltaEspaco: Boolean;
var
  Livre, Total, Minimo: Cardinal;
begin
  Result := False;
  Minimo := {#EspacoLivreMinimoMB};
#ifdef Ensaio
  Minimo := StrToIntDef(ExpandConstant('{param:ENSAIOESPACOMB|{#EspacoLivreMinimoMB}}'), {#EspacoLivreMinimoMB});
#endif
  if GetSpaceOnDisk(AddBackslash(ExtractFileDrive(ExpandConstant('{app}'))), True, Livre, Total) then
    Result := Livre < Minimo
  else
    Log('Nao deu para medir o espaco livre.');
end;

#ifdef Ensaio
function PediuNoEnsaio(Opcao: String): Boolean;
var
  I: Integer;
begin
  Result := False;
  for I := 1 to ParamCount do
    if CompareText(ParamStr(I), Opcao) = 0 then
      Result := True;
end;
#endif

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

{ O primeiro arquivo de Pasta que outro programa segura, ou vazio. Somente leitura fica de fora: nunca abre para escrita, }
{ e a instalação o troca assim mesmo. }
function PrimeiroPreso(Pasta: String): String;
var
  Achado: TFindRec;
  Caminho: String;
begin
  Result := '';
  if FindFirst(AddBackslash(Pasta) + '*', Achado) then
  try
    repeat
      if (Achado.Name <> '.') and (Achado.Name <> '..') then
      begin
        Caminho := AddBackslash(Pasta) + Achado.Name;
        if Achado.Attributes and FILE_ATTRIBUTE_DIRECTORY <> 0 then
          Result := PrimeiroPreso(Caminho)
        else if (Achado.Attributes and $1 = 0) and Preso(Caminho) then
          Result := Caminho;
      end;
    until (Result <> '') or not FindNext(Achado);
  finally
    FindClose(Achado);
  end;
end;

{ Antivírus e indexador seguram arquivo por instantes: espera até o prazo. }
function BibliotecasLivres(PrazoMs: Cardinal): Boolean;
var
  Inicio: Cardinal;
  Arquivo: String;
begin
  Inicio := WinTickCount;
  repeat
    Arquivo := PrimeiroPreso(ExpandConstant('{app}\app'));
    if Arquivo = '' then
      Arquivo := PrimeiroPreso(ExpandConstant('{app}\runtime'));
    Result := Arquivo = '';
    if Result or (WinTickCount - Inicio >= PrazoMs) then
      break;
    Sleep(500);
  until False;
  if not Result then
    Log('Arquivo em uso: ' + Arquivo);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := '';
  { Antes de fechar o programa e de apagar as bibliotecas velhas. }
  if FaltaEspaco then
  begin
    Result := 'Falta espaço: o Barber Flow precisa de {#EspacoLivreMinimoMB} MB livres neste computador. Libere espaço e abra o instalador de novo. Nada foi mudado.';
    exit;
  end;
  if HaProgramaAberto then
    if SuppressibleMsgBox('O Barber Flow está aberto. Posso fechar para continuar?', mbConfirmation, MB_OKCANCEL, IDOK) <> IDOK then
      Result := 'Feche o Barber Flow e abra o instalador de novo.'
    else if not GarantirFechado(not WizardSilent) then
      Result := 'O Barber Flow continua aberto. Feche a janela dele e abra o instalador de novo.';
  { As bibliotecas velhas são apagadas antes da cópia: parar no meio por um arquivo preso deixaria o programa sem abrir. }
  if (Result = '') and JaEraOBarber then
    if not BibliotecasLivres(10000) then
      Result := 'Um arquivo do Barber Flow está em uso por outro programa (um antivírus, por exemplo). Reinicie o computador e abra o instalador de novo. Nada foi mudado.';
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

{ Apaga o que há em Pasta, menos as cópias de segurança. Verdadeiro se ficou alguma lá dentro; o que não deu, em Falhou. }
function ApagarMenosAsCopias(Pasta: String; var Falhou: Boolean): Boolean;
var
  Achado: TFindRec;
  Caminho: String;
  Deu: Boolean;
begin
  Result := False;
  if FindFirst(AddBackslash(Pasta) + '*', Achado) then
  try
    repeat
      if (Achado.Name <> '.') and (Achado.Name <> '..') then
      begin
        Caminho := AddBackslash(Pasta) + Achado.Name;
        Deu := True;
        if Achado.Attributes and FILE_ATTRIBUTE_DIRECTORY = 0 then
        begin
          { Cópia que a pessoa salvou: fica, e a pasta em que está também. }
          if Pos('{#NomeDaCopia}', Lowercase(Achado.Name)) = 1 then
            Result := True
          else
            Deu := DeleteFile(Caminho);
        end
        else if CompareText(Achado.Name, '{#PastaDasCopias}') = 0 then
          Result := True
        else if Achado.Attributes and $400 <> 0 then
          { Atalho de pasta: tira o atalho e nunca entra nele, que o que há do outro lado não é daqui. }
          Deu := RemoveDir(Caminho)
        else if ApagarMenosAsCopias(Caminho, Falhou) then
          Result := True
        else
          Deu := RemoveDir(Caminho);
        if not Deu then
        begin
          Log('Nao apaguei: ' + Caminho);
          Falhou := True;
        end;
      end;
    until not FindNext(Achado);
  finally
    FindClose(Achado);
  end;
end;

{ Pasta que é só um atalho (junção ou ligação) para outra. }
function EAtalho(Caminho: String): Boolean;
var
  Atributos: Integer;
begin
  Atributos := WinGetFileAttributes(Caminho);
  Result := (Atributos <> -1) and (Atributos and $400 <> 0);
end;

{ Os dados só saem com um "Sim" clicado pela pessoa. Desinstalação automática (silenciosa) nunca apaga. }
procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  Dados: String;
  Apagar, Falhou: Boolean;
begin
  if CurUninstallStep = usUninstall then
    RegDeleteValue(HKEY_CURRENT_USER, '{#ChaveDoInicio}', '{#NomeNoInicio}');
  if CurUninstallStep <> usPostUninstall then
    exit;
  Dados := ExpandConstant('{#PastaDosDados}');
  if not DirExists(Dados) then
    exit;
  { A pasta inteira apontada para outro lugar: não se sabe o que mais há lá. Nem pergunta, e não apaga nada. }
  if EAtalho(Dados) then
  begin
    Log('A pasta dos dados e um atalho; nada foi apagado.');
    if not UninstallSilent then
      MsgBox('Os dados da barbearia não foram apagados. A pasta ' + Dados + ' é um atalho para outro lugar, e eles continuam lá.',
        mbInformation, MB_OK);
    exit;
  end;
  Apagar := False;
  if not UninstallSilent then
    Apagar := MsgBox('Apagar também os dados da barbearia (agenda, clientes, serviços e conversas)?' + #13#10 + #13#10 +
      'Se apagar, não dá para desfazer. As cópias de segurança NÃO são apagadas: as automáticas ficam em ' +
      Dados + '\dados\{#PastaDasCopias} e as que você salvou com o nome {#NomeDaCopia} ficam onde estão.' + #13#10 + #13#10 +
      'Se não apagar, tudo continua guardado neste computador.', mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES;
#ifdef Ensaio
  if PediuNoEnsaio('/ENSAIOAPAGARDADOS') then
    Apagar := True;
#endif
  if not Apagar then
    exit;
  Falhou := False;
  if not ApagarMenosAsCopias(Dados, Falhou) then
    if not RemoveDir(Dados) then
      Falhou := True;
  if Falhou then
    SuppressibleMsgBox('Não deu para apagar tudo. O que sobrou está em ' + Dados, mbError, MB_OK, IDOK);
end;
