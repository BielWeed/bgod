// Roda um programa como outro usuario do Windows, na mesma tela. So a prova do CI usa (provar-cliente.ps1).
// CreateProcessWithLogonW com ambiente nulo monta o ambiente do PERFIL do outro usuario: LOCALAPPDATA e USERPROFILE sao dele.
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using Microsoft.Win32.SafeHandles;

public class RegraDeTela : AccessRule
{
    public RegraDeTela(IdentityReference quem, int acesso)
        : base(quem, acesso, false, InheritanceFlags.None, PropagationFlags.None, AccessControlType.Allow) { }
}

// A lista de acesso da estacao de janelas e da area de trabalho: sem ela o outro usuario abre processo e nao abre janela.
public class AcessoDaTela : NativeObjectSecurity
{
    public AcessoDaTela(SafeHandle alvo) : base(false, ResourceType.WindowObject, alvo, AccessControlSections.Access) { }
    public override Type AccessRightType { get { return typeof(int); } }
    public override Type AccessRuleType { get { return typeof(RegraDeTela); } }
    public override Type AuditRuleType { get { return typeof(AuditRule); } }
    public override AccessRule AccessRuleFactory(IdentityReference quem, int acesso, bool herdada, InheritanceFlags heranca,
        PropagationFlags propagacao, AccessControlType tipo)
    {
        return new RegraDeTela(quem, acesso);
    }
    public override AuditRule AuditRuleFactory(IdentityReference quem, int acesso, bool herdada, InheritanceFlags heranca,
        PropagationFlags propagacao, AuditFlags marcas)
    {
        throw new NotSupportedException();
    }
    public void Liberar(SafeHandle alvo, IdentityReference quem, int acesso)
    {
        AddAccessRule(new RegraDeTela(quem, acesso));
        Persist(alvo, AccessControlSections.Access);
    }
}

public static class OutroUsuario
{
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    struct STARTUPINFO
    {
        public int cb;
        public string lpReserved, lpDesktop, lpTitle;
        public int dwX, dwY, dwXSize, dwYSize, dwXCountChars, dwYCountChars, dwFillAttribute, dwFlags;
        public short wShowWindow, cbReserved2;
        public IntPtr lpReserved2, hStdInput, hStdOutput, hStdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    struct PROCESS_INFORMATION
    {
        public IntPtr hProcess, hThread;
        public int dwProcessId, dwThreadId;
    }

    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool CreateProcessWithLogonW(string usuario, string dominio, string senha, int marcas, string programa,
        StringBuilder comando, int criacao, IntPtr ambiente, string pasta, ref STARTUPINFO inicio, out PROCESS_INFORMATION processo);
    [DllImport("kernel32.dll")] static extern uint WaitForSingleObject(IntPtr h, uint ms);
    [DllImport("kernel32.dll")] static extern bool GetExitCodeProcess(IntPtr h, out int codigo);
    [DllImport("kernel32.dll")] static extern bool TerminateProcess(IntPtr h, uint codigo);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
    [DllImport("kernel32.dll")] static extern uint GetCurrentThreadId();
    [DllImport("user32.dll")] static extern IntPtr GetProcessWindowStation();
    [DllImport("user32.dll")] static extern IntPtr GetThreadDesktop(uint linha);

    public static void LiberarTela(string sid)
    {
        var quem = new SecurityIdentifier(sid);
        var estacao = new SafeWaitHandle(GetProcessWindowStation(), false);
        new AcessoDaTela(estacao).Liberar(estacao, quem, 0x000F037F);
        var area = new SafeWaitHandle(GetThreadDesktop(GetCurrentThreadId()), false);
        new AcessoDaTela(area).Liberar(area, quem, 0x000F01FF);
    }

    // Devolve o codigo de saida; -1000 quando passou do prazo (o processo e encerrado).
    public static int Rodar(string usuario, string senha, string programa, string comando, string pasta, int prazoMs)
    {
        var inicio = new STARTUPINFO();
        inicio.cb = Marshal.SizeOf(typeof(STARTUPINFO));
        PROCESS_INFORMATION processo;
        const int COM_PERFIL = 1;
        if (!CreateProcessWithLogonW(usuario, ".", senha, COM_PERFIL, programa, new StringBuilder(comando), 0, IntPtr.Zero,
                pasta, ref inicio, out processo))
            throw new Win32Exception(Marshal.GetLastWin32Error());
        try
        {
            if (WaitForSingleObject(processo.hProcess, (uint)prazoMs) != 0)
            {
                TerminateProcess(processo.hProcess, 1);
                return -1000;
            }
            int codigo;
            GetExitCodeProcess(processo.hProcess, out codigo);
            return codigo;
        }
        finally
        {
            CloseHandle(processo.hThread);
            CloseHandle(processo.hProcess);
        }
    }
}
