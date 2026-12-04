using System;
using System.Collections.Concurrent;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using System.Threading.Tasks;

namespace PhotoDrop;

internal sealed class LanDiscovery : IDisposable
{
    private const uint Pending = 9506;
    private const uint Cancelled = 1223;
    private const string Sender = "_photodrop-tx._tcp.local";
    private static readonly DnsCallback RegisterCallback = Registered;
    private static readonly DnsCallback DeregisterCallback = (_, _, result) =>
    {
        if (result != IntPtr.Zero) DnsServiceFreeInstance(result);
    };
    private static readonly DnsCallback BrowseCallback = Browsed;
    private readonly ConcurrentDictionary<string, DateTimeOffset> phones = new(StringComparer.OrdinalIgnoreCase);
    private RegisterRequest registration;
    private IntPtr instance;
    private IntPtr cancellation;

    public async Task<bool> Start(StartupInfo info, string type = "_photodrop._tcp.local")
    {
        string host = Regex.Replace(Environment.MachineName, "[^A-Za-z0-9-]", "-").Trim('-');
        if (string.IsNullOrEmpty(host)) host = "PhotoDrop-PC";
        string name = (host.Length > 40 ? host[..40] : host) + " (Windows)";
        IntPtr[] keys = new[] { "id", "v", "os" }.Select(Marshal.StringToCoTaskMemUni).ToArray();
        IntPtr[] values = new[] { info.Id, "1", "windows" }.Select(Marshal.StringToCoTaskMemUni).ToArray();
        try
        {
            instance = DnsServiceConstructInstance($"{name}.{type}", $"{host}.local",
                IntPtr.Zero, IntPtr.Zero, checked((ushort)info.Lan), 0, 0, 3, keys, values);
        }
        finally
        {
            foreach (IntPtr pointer in keys.Concat(values)) Marshal.FreeCoTaskMem(pointer);
        }

        StartBrowse();
        if (instance == IntPtr.Zero) return false;

        var completion = new TaskCompletionSource<uint>(TaskCreationOptions.RunContinuationsAsynchronously);
        GCHandle context = GCHandle.Alloc(completion);
        registration = new RegisterRequest
        {
            Version = 1, Instance = instance, Callback = RegisterCallback, Context = GCHandle.ToIntPtr(context),
        };
        uint status = DnsServiceRegister(ref registration, IntPtr.Zero);
        if (status != Pending)
        {
            context.Free();
            return false;
        }
        return await completion.Task.WaitAsync(TimeSpan.FromSeconds(5)) == 0;
    }

    private static void Registered(uint status, IntPtr context, IntPtr result)
    {
        if (result != IntPtr.Zero) DnsServiceFreeInstance(result);
        var handle = GCHandle.FromIntPtr(context);
        if (handle.Target is TaskCompletionSource<uint> completion) completion.TrySetResult(status);
        handle.Free();
    }

    private void StartBrowse()
    {
        cancellation = Marshal.AllocHGlobal(IntPtr.Size);
        Marshal.WriteIntPtr(cancellation, IntPtr.Zero);
        var state = new BrowseState(phones, cancellation);
        GCHandle context = GCHandle.Alloc(state);
        var request = new BrowseRequest { Version = 1, Query = Sender, Callback = BrowseCallback, Context = GCHandle.ToIntPtr(context) };
        if (DnsServiceBrowse(ref request, cancellation) != Pending)
        {
            context.Free();
            Marshal.FreeHGlobal(cancellation);
            cancellation = IntPtr.Zero;
        }
    }

    public string[] Phones()
    {
        DateTimeOffset now = DateTimeOffset.UtcNow;
        foreach (var phone in phones)
            if (phone.Value <= now) phones.TryRemove(phone);
        return phones.Keys.Order().ToArray();
    }

    private sealed record BrowseState(ConcurrentDictionary<string, DateTimeOffset> Phones, IntPtr Cancel);

    private static void Browsed(uint status, IntPtr context, IntPtr records)
    {
        var handle = GCHandle.FromIntPtr(context);
        try
        {
            if (handle.Target is not BrowseState state) return;
            if (status == Cancelled)
            {
                Marshal.FreeHGlobal(state.Cancel);
                handle.Free();
                return;
            }
            if (status != 0) return;
            DateTimeOffset now = DateTimeOffset.UtcNow;
            for (IntPtr record = records; record != IntPtr.Zero;)
            {
                var value = Marshal.PtrToStructure<PtrRecord>(record);
                record = value.Next;
                if (value.Type != 12 || value.Target == IntPtr.Zero) continue;
                string? full = Marshal.PtrToStringUni(value.Target)?.TrimEnd('.');
                string suffix = "." + Sender;
                if (full == null || !full.EndsWith(suffix, StringComparison.OrdinalIgnoreCase)) continue;
                string name = full[..^suffix.Length];
                if (value.Ttl == 0) state.Phones.TryRemove(name, out _);
                else state.Phones[name] = now.AddSeconds(Math.Min(value.Ttl, 300));
            }
        }
        finally
        {
            if (records != IntPtr.Zero) DnsRecordListFree(records, 1);
        }
    }

    public void Dispose()
    {
        if (cancellation != IntPtr.Zero)
        {
            DnsServiceBrowseCancel(cancellation);
            cancellation = IntPtr.Zero; // Freed in the cancellation callback.
        }
        if (instance == IntPtr.Zero) return;
        registration.Callback = DeregisterCallback;
        registration.Context = IntPtr.Zero;
        if (registration.Instance != IntPtr.Zero) DnsServiceDeRegister(ref registration, IntPtr.Zero);
        DnsServiceFreeInstance(instance);
        instance = IntPtr.Zero;
    }

    [UnmanagedFunctionPointer(CallingConvention.Winapi)]
    private delegate void DnsCallback(uint status, IntPtr context, IntPtr data);

    [StructLayout(LayoutKind.Sequential)]
    private struct RegisterRequest
    {
        public uint Version, InterfaceIndex;
        public IntPtr Instance;
        public DnsCallback Callback;
        public IntPtr Context, Credentials;
        public int UnicastEnabled;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct BrowseRequest
    {
        public uint Version, InterfaceIndex;
        [MarshalAs(UnmanagedType.LPWStr)] public string Query;
        public DnsCallback Callback;
        public IntPtr Context;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PtrRecord
    {
        public IntPtr Next, Name;
        public ushort Type, DataLength;
        public uint Flags, Ttl, Reserved;
        public IntPtr Target;
    }

    [DllImport("dnsapi.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern IntPtr DnsServiceConstructInstance(string name, string host, IntPtr ip4, IntPtr ip6,
        ushort port, ushort priority, ushort weight, uint count, IntPtr[] keys, IntPtr[] values);
    [DllImport("dnsapi.dll")] private static extern void DnsServiceFreeInstance(IntPtr instance);
    [DllImport("dnsapi.dll")] private static extern uint DnsServiceRegister(ref RegisterRequest request, IntPtr cancel);
    [DllImport("dnsapi.dll")] private static extern uint DnsServiceDeRegister(ref RegisterRequest request, IntPtr cancel);
    [DllImport("dnsapi.dll")] private static extern uint DnsServiceBrowse(ref BrowseRequest request, IntPtr cancel);
    [DllImport("dnsapi.dll")] private static extern uint DnsServiceBrowseCancel(IntPtr cancel);
    [DllImport("dnsapi.dll")] private static extern void DnsRecordListFree(IntPtr records, int freeType);
}
