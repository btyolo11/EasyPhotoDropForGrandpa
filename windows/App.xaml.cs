using System;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using System.Threading;
using System.Windows;

namespace PhotoDrop;

public partial class App : Application
{
    private Mutex? instance;

    protected override void OnStartup(StartupEventArgs args)
    {
        base.OnStartup(args);
        if (args.Args.Contains("--smoke-test"))
        {
            _ = Smoke();
            return;
        }
        instance = new Mutex(true, @"Local\PhotoDrop-Windows", out bool first);
        if (!first)
        {
            if (!args.Args.Contains("--background"))
                MessageBox.Show("EasyPhotoDropForGrandpa est déjà actif. Ouvre-le depuis l’icône près de l’horloge.", "EasyPhotoDropForGrandpa");
            Shutdown();
            return;
        }
        var window = new MainWindow();
        MainWindow = window;
        if (!args.Args.Contains("--background")) window.Show();
    }

    private async Task Smoke()
    {
        string profile = Directory.CreateTempSubdirectory("photodrop-test-").FullName;
        MainWindow? window = null;
        int exitCode = 1;
        try
        {
            window = new MainWindow(true);
            window.Show();
            if (!window.CheckWindow()) throw new IOException("Vue d’accueil invalide.");
            using var receiver = new Receiver();
            StartupInfo info = await receiver.Start(profile);
            Snapshot snapshot = await receiver.Request<Snapshot>("/snapshot");
            if (info.Lan <= 0 || info.Id.Length != 24 || !Directory.Exists(snapshot.Folder) ||
                snapshot.Devices.Length != 0 || snapshot.Batches.Length != 0)
                throw new IOException("État initial du récepteur invalide.");
            var pairing = await receiver.Request<System.Collections.Generic.Dictionary<string, string>>("/pair/open", new { });
            if (pairing["code"].Length != 4 || !pairing["code"].All(char.IsAsciiDigit)) throw new IOException("Code d’appairage invalide.");
            using var discovery = new LanDiscovery();
            if (!await discovery.Start(info)) throw new IOException("Windows a refusé la publication Bonjour.");
            exitCode = 0;
        }
        catch (Exception error)
        {
            File.WriteAllText(Path.Combine(Path.GetTempPath(), "photodrop-smoke-error.txt"), error.ToString());
        }
        finally
        {
            try { Directory.Delete(profile, true); } catch (IOException) { }
            if (window != null) window.Quit(exitCode);
            else Shutdown(exitCode);
        }
    }

    protected override void OnExit(ExitEventArgs args)
    {
        instance?.Dispose();
        base.OnExit(args);
    }
}
