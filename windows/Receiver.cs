using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Threading.Tasks;

namespace PhotoDrop;

internal sealed record StartupInfo(int Lan, int Local, string Id);
internal sealed record Phone(string Id, string Name);
internal sealed record Offer(string Id, string Name, string Code);
internal sealed record Batch(string Id, string Name, string Decision, DateTimeOffset Created, int Count, long Total, long Received, int Completed)
{
    public bool Active => Decision == "accepted" && Completed < Count;
    public bool Finished => Decision == "accepted" && Completed == Count;
}
internal sealed record ReceivedFile(string Name, long Size, string Path, bool Duplicate);
internal sealed record Snapshot(string Folder, bool Auto, Offer[] Offers, Phone[] Devices, Batch[] Batches, ReceivedFile[] Files);

internal sealed class Receiver : IDisposable
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    private readonly HttpClient http = new(new HttpClientHandler { UseProxy = false, AllowAutoRedirect = false })
        { Timeout = TimeSpan.FromSeconds(4) };
    private Process? process;
    private StartupInfo? info;

    public bool Running => info != null && process is { HasExited: false };
    public event Action? Stopped;

    public async Task<StartupInfo> Start(string? testRoot = null)
    {
        if (Running) return info!;
        string state = testRoot == null
            ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PhotoDrop", "Receiver")
            : Path.Combine(testRoot, "receiver");
        string folder = testRoot == null ? Path.Combine(DownloadsFolder(), "PhotoDrop") : Path.Combine(testRoot, "reception");
        string key = Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(32));
        string executable = Path.Combine(AppContext.BaseDirectory, "photodrop-receiver.exe");
        var launch = new ProcessStartInfo(executable)
        {
            UseShellExecute = false, CreateNoWindow = true,
            RedirectStandardInput = true, RedirectStandardOutput = true, RedirectStandardError = true,
        };
        launch.ArgumentList.Add(state);
        launch.ArgumentList.Add(folder);
        launch.Environment["PHOTODROP_CONTROL"] = key;
        var child = Process.Start(launch) ?? throw new IOException("Impossible de démarrer la réception.");
        process = child;
        var errors = child.StandardError.ReadToEndAsync();
        try
        {
            string? line = await child.StandardOutput.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(8));
            if (line == null)
            {
                string reason = (await errors.WaitAsync(TimeSpan.FromSeconds(2))).Trim();
                throw new IOException(string.IsNullOrEmpty(reason) ? "Le moteur de réception s’est arrêté." : reason);
            }
            info = JsonSerializer.Deserialize<StartupInfo>(line, Json)
                ?? throw new IOException("Le moteur de réception n’a pas donné son adresse.");
            http.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", key);
            child.Exited += (_, _) => Stopped?.Invoke();
            child.EnableRaisingEvents = true;
            return info;
        }
        catch
        {
            Stop();
            throw;
        }
    }

    public async Task<T> Request<T>(string route, object? body = null)
    {
        if (!Running) throw new IOException("La réception locale est indisponible.");
        var url = new Uri($"http://127.0.0.1:{info!.Local}{route}");
        using var request = new HttpRequestMessage(body == null ? HttpMethod.Get : HttpMethod.Post, url);
        if (body != null) request.Content = JsonContent.Create(body, options: Json);
        using var response = await http.SendAsync(request);
        if (!response.IsSuccessStatusCode)
        {
            string content = await response.Content.ReadAsStringAsync();
            using var error = JsonDocument.Parse(content);
            throw new IOException(error.RootElement.GetProperty("error").GetString());
        }
        return await response.Content.ReadFromJsonAsync<T>(Json) ?? throw new IOException("Réponse locale vide.");
    }

    public static string[] Addresses(int port) => NetworkInterface.GetAllNetworkInterfaces()
        .Where(adapter => adapter.OperationalStatus == OperationalStatus.Up && adapter.NetworkInterfaceType != NetworkInterfaceType.Loopback)
        .SelectMany(adapter => adapter.GetIPProperties().UnicastAddresses)
        .Where(address => address.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(address.Address))
        .Select(address => $"{address.Address}:{port}").Distinct().Order().ToArray();

    private static string DownloadsFolder()
    {
        Guid downloads = new("374DE290-123F-4565-9164-39C4925E467B");
        if (SHGetKnownFolderPath(ref downloads, 0, IntPtr.Zero, out IntPtr result) != 0)
            return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads");
        try { return Marshal.PtrToStringUni(result)!; }
        finally { Marshal.FreeCoTaskMem(result); }
    }

    [DllImport("shell32.dll")]
    private static extern int SHGetKnownFolderPath(ref Guid folder, uint flags, IntPtr token, out IntPtr path);

    public void Stop()
    {
        info = null;
        if (process is not { } child) return;
        process = null;
        try
        {
            child.EnableRaisingEvents = false;
            child.StandardInput.Close();
            if (!child.WaitForExit(500)) child.Kill();
        }
        catch (InvalidOperationException) { }
        finally { child.Dispose(); }
    }

    public void Dispose()
    {
        Stop();
        http.Dispose();
    }
}
