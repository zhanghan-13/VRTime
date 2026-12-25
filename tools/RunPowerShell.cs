using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;

// Build as WinExe. Task Scheduler must never start a console subsystem process directly.
internal static class RunPowerShell
{
    private const int JobObjectExtendedLimitInformation = 9;
    private const uint KillOnJobClose = 0x2000;

    [StructLayout(LayoutKind.Sequential)]
    private struct JobLimits
    {
        public long ProcessTime, JobTime;
        public uint Flags;
        public UIntPtr MinWorkingSet, MaxWorkingSet;
        public uint ActiveProcesses;
        public UIntPtr Affinity;
        public uint Priority, Scheduling;
        public ulong Reads, Writes, Other, ReadBytes, WriteBytes, OtherBytes;
        public UIntPtr ProcessMemory, JobMemory, PeakProcessMemory, PeakJobMemory;
    }

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    private static extern IntPtr CreateJobObject(IntPtr attributes, string name);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool SetInformationJobObject(IntPtr job, int info, ref JobLimits limits, int size);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);

    private static int Main(string[] args)
    {
        try
        {
            // The sole, non-inheritable job handle lives until this process exits.
            // Join before starting PowerShell so a task stop cannot leave workers behind.
            var job = CreateJobObject(IntPtr.Zero, null);
            var limits = new JobLimits { Flags = KillOnJobClose };
            if (job == IntPtr.Zero ||
                !SetInformationJobObject(job, JobObjectExtendedLimitInformation, ref limits, Marshal.SizeOf(limits)) ||
                !AssignProcessToJobObject(job, Process.GetCurrentProcess().Handle))
                return Marshal.GetLastWin32Error();

            // Only switches and file names are passed to these tasks.
            if (args.Length == 0 || Array.Exists(args, a => a.Contains("\"") || a.EndsWith("\\")))
                return 87;
            var start = new ProcessStartInfo {
                FileName = Path.Combine(Environment.SystemDirectory, @"WindowsPowerShell\v1.0\powershell.exe"),
                Arguments = String.Join(" ", Array.ConvertAll(args, a => "\"" + a + "\"")),
                UseShellExecute = false,
                CreateNoWindow = true
            };
            using (var child = Process.Start(start))
            {
                child.WaitForExit();
                return child.ExitCode;
            }
        }
        catch (Exception e)
        {
            return e.HResult;
        }
    }
}
