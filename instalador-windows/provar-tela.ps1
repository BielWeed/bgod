# A janela cabe num notebook de 1366x768 com a barra de tarefas, a 100%, 125% e 150%? Muda a resolucao da tela: so no CI.
# LIMITE: a escala e a do Java (sun.java2d.uiScale), o mesmo caminho que a janela usa quando o Windows esta em 125% ou 150%,
# mas nao e o ajuste do Windows em si (que so vale depois de sair da conta).
param([Parameter(Mandatory)][string]$Instalador)
$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true') { throw 'Esta prova muda a tela e instala programa: so roda no CI.' }
. "$PSScriptRoot\prova-comum.ps1"
Add-Type -AssemblyName System.Drawing
Add-Type @'
using System; using System.Runtime.InteropServices;
public static class Monitor1 {
  [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Ansi)]
  public struct DEVMODE {
    [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string dmDeviceName;
    public short dmSpecVersion, dmDriverVersion, dmSize, dmDriverExtra;
    public int dmFields, dmPositionX, dmPositionY, dmDisplayOrientation, dmDisplayFixedOutput;
    public short dmColor, dmDuplex, dmYResolution, dmTTOption, dmCollate;
    [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)] public string dmFormName;
    public short dmLogPixels;
    public int dmBitsPerPel, dmPelsWidth, dmPelsHeight, dmDisplayFlags, dmDisplayFrequency, dmICMMethod, dmICMIntent,
      dmMediaType, dmDitherType, dmReserved1, dmReserved2, dmPanningWidth, dmPanningHeight;
  }
  [StructLayout(LayoutKind.Sequential)] public struct RECT { public int Left, Top, Right, Bottom; }
  [DllImport("user32.dll")] static extern int EnumDisplaySettings(string tela, int modo, ref DEVMODE dm);
  [DllImport("user32.dll")] static extern int ChangeDisplaySettings(ref DEVMODE dm, int marcas);
  [DllImport("user32.dll")] static extern bool SystemParametersInfo(uint acao, uint n, ref RECT r, uint marcas);
  [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out RECT r);
  [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr h, int qual, out RECT r, int tamanho);
  static DEVMODE Novo() { var dm = new DEVMODE(); dm.dmSize = (short)Marshal.SizeOf(typeof(DEVMODE)); return dm; }
  public static string Atual() { var dm = Novo(); EnumDisplaySettings(null, -1, ref dm); return dm.dmPelsWidth + "x" + dm.dmPelsHeight; }
  public static int Mudar(int largura, int altura) {
    var dm = Novo(); EnumDisplaySettings(null, -1, ref dm);
    dm.dmPelsWidth = largura; dm.dmPelsHeight = altura; dm.dmFields = 0x80000 | 0x100000;
    return ChangeDisplaySettings(ref dm, 0);
  }
  // Area util = a tela sem a barra de tarefas.
  public static bool PorAreaUtil(int largura, int altura) { var r = new RECT { Right = largura, Bottom = altura }; return SystemParametersInfo(0x2F, 0, ref r, 2); }
  public static RECT AreaUtil() { var r = new RECT(); SystemParametersInfo(0x30, 0, ref r, 0); return r; }
  // O contorno que a pessoa ve (sem a borda invisivel do Windows 10 e 11).
  public static RECT Contorno(IntPtr h) { RECT r; if (DwmGetWindowAttribute(h, 9, out r, 16) != 0) GetWindowRect(h, out r); return r; }
}
'@

$programa = "$env:LOCALAPPDATA\Programs\Barber Flow"
$exe = "$programa\Barber Flow.exe"
$banco = "$env:LOCALAPPDATA\BarberFlow\dados\barber-flow.db"
$jcmd = "$env:JAVA_HOME\bin\jcmd.exe"
$env:SKIKO_RENDER_API = 'SOFTWARE'

Conferir ((Rodar $Instalador) -eq 0) 'instalou'
Diz "tela antes: $([Monitor1]::Atual())"
Conferir ([Monitor1]::Mudar(1366, 768) -eq 0 -and [Monitor1]::Atual() -eq '1366x768') "tela em 1366x768 (agora $([Monitor1]::Atual()))"
Conferir ([Monitor1]::PorAreaUtil(1366, 728)) 'barra de tarefas de 40 pontos reservada'
Start-Sleep 3
$util = [Monitor1]::AreaUtil()
Conferir ($util.Bottom -le 728 -and $util.Right -eq 1366) "area util $($util.Left),$($util.Top) ate $($util.Right),$($util.Bottom)"

$erros = @()
$cultura = [Globalization.CultureInfo]::InvariantCulture
foreach ($escala in 1.0, 1.25, 1.5) {
    $texto = $escala.ToString($cultura)
    $env:JAVA_TOOL_OPTIONS = "-Dsun.java2d.uiScale=$texto"
    try { $app = AbrirPrograma $exe } finally { Remove-Item Env:JAVA_TOOL_OPTIONS }
    Start-Sleep 8
    Conferir ((Propriedade $jcmd $app 'sun.java2d.uiScale') -eq $texto) "o programa abriu com a escala $texto"
    $j = JanelaPrincipal
    $r = [Monitor1]::Contorno($j.H)
    $largura = $r.Right - $r.Left; $altura = $r.Bottom - $r.Top
    Diz "escala $texto - janela em $($r.Left),$($r.Top) com ${largura}x${altura}"
    try {
        $foto = New-Object Drawing.Bitmap 1366, 768
        $pincel = [Drawing.Graphics]::FromImage($foto)
        $pincel.CopyFromScreen(0, 0, 0, 0, $foto.Size)
        $foto.Save("$env:RUNNER_TEMP\tela-$([int]($escala * 100)).png")
        $pincel.Dispose(); $foto.Dispose()
    } catch { Diz "AVISO: nao deu para fotografar a tela: $($_.Exception.Message)" }
    if ($r.Left -lt $util.Left - 1 -or $r.Top -lt $util.Top - 1 -or $r.Right -gt $util.Right + 1 -or $r.Bottom -gt $util.Bottom + 1) {
        $erros += "a $texto a janela (${largura}x${altura} em $($r.Left),$($r.Top)) passa da tela"
    }
    # Nem encolhida a toa: usa o que pedia (1280x800) ou o que a tela da.
    $pelaTela = @{ L = [Math]::Min(1280 * $escala, $util.Right - $util.Left); A = [Math]::Min(800 * $escala, $util.Bottom - $util.Top) }
    if ($largura -lt $pelaTela.L - 32 -or $altura -lt $pelaTela.A - 32) { $erros += "a $texto a janela ficou pequena demais (${largura}x${altura})" }
    FecharPeloX $app
}
Conferir ($erros.Count -eq 0) "a janela cabe em 1366x768 nas tres escalas $($erros -join '; ')"
Conferir ((Rodar "$programa\unins000.exe") -eq 0) 'desinstalou'
Write-Output 'PROVA DA TELA COMPLETA.'
