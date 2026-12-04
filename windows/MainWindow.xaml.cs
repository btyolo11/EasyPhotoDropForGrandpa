using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Microsoft.Win32;
using Forms = System.Windows.Forms;

namespace PhotoDrop;

public partial class MainWindow : Window
{
    private static readonly SemaphoreSlim ThumbnailSlots = new(2);
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private readonly Receiver receiver = new();
    private readonly DispatcherTimer timer = new() { Interval = TimeSpan.FromSeconds(1) };
    private readonly Forms.NotifyIcon tray;
    private readonly System.Drawing.Icon trayIcon;
    private LanDiscovery? discovery;
    private Snapshot? snapshot;
    private StartupInfo? info;
    private DateTimeOffset pairUntil;
    private readonly Dictionary<string, (DateTimeOffset Time, long Bytes)> samples = new();
    private readonly HashSet<string> completed = new();
    private readonly Dictionary<StackPanel, string> panelKeys = new();
    private bool initialized, quitting, polling, starting;

    public MainWindow() : this(false) { }

    internal MainWindow(bool smoke)
    {
        InitializeComponent();
        ApplyTheme();
        var menu = new Forms.ContextMenuStrip();
        menu.Items.Add("Ouvrir PhotoDrop", null, (_, _) => ShowWindow());
        menu.Items.Add("Quitter PhotoDrop", null, (_, _) => Quit());
        using var icon = Application.GetResourceStream(new Uri("pack://application:,,,/PhotoDrop.ico")).Stream;
        trayIcon = new System.Drawing.Icon(icon);
        tray = new Forms.NotifyIcon
        {
            Icon = trayIcon, Text = "PhotoDrop", Visible = !smoke, ContextMenuStrip = menu,
        };
        tray.DoubleClick += (_, _) => ShowWindow();
        tray.BalloonTipClicked += (_, _) => ShowWindow();
        using var run = Registry.CurrentUser.OpenSubKey(RunKey);
        LaunchOnLogin.IsChecked = run?.GetValue("PhotoDrop") is string;
        receiver.Stopped += () => Dispatcher.BeginInvoke(() => SetUnavailable("Le moteur de réception s’est arrêté."));
        timer.Tick += async (_, _) => await Poll();
        if (!smoke) _ = Start();
    }

    private void ApplyTheme()
    {
        object? setting = Registry.GetValue(@"HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize",
            "AppsUseLightTheme", 1);
        if (setting is not 0) return;
        Resources["Canvas"] = Brush("#0B1220");
        Resources["Surface"] = Brush("#17243A");
        Resources["Ink"] = Brush("#EEF5FF");
        Resources["Muted"] = Brush("#ACBFDB");
        Resources["Accent"] = Brush("#8AB8FF");
        Resources["OnAccent"] = Brush("#0D234B");
    }

    private static Brush Brush(string hex) => (Brush)new BrushConverter().ConvertFromString(hex)!;

    private async Task Start()
    {
        if (starting || quitting) return;
        starting = true;
        try
        {
            RetryButton.Visibility = Visibility.Collapsed;
            Problem.Visibility = Visibility.Collapsed;
            Connection.Text = "Démarrage de la réception…";
            info = await receiver.Start();
            if (quitting) return;
            Connection.Text = "Prêt à recevoir";
            PairButton.IsEnabled = true;
            timer.Start();
            discovery = new LanDiscovery();
            if (!await discovery.Start(info)) ShowProblem("La découverte automatique est indisponible. Utilise l’adresse du PC.");
        }
        catch (Exception error)
        {
            if (receiver.Running) ShowProblem("La découverte automatique est indisponible. Utilise l’adresse du PC.");
            else SetUnavailable(error.Message);
        }
        finally { starting = false; }
    }

    private void SetUnavailable(string message)
    {
        if (quitting) return;
        timer.Stop();
        discovery?.Dispose();
        discovery = null;
        receiver.Stop();
        info = null;
        PairButton.IsEnabled = false;
        Connection.Text = "Réception indisponible";
        RetryButton.Visibility = Visibility.Visible;
        ShowProblem(message);
    }

    private async Task Poll()
    {
        if (polling || info == null || quitting) return;
        polling = true;
        try
        {
            if (pairUntil <= DateTimeOffset.UtcNow) PairCode.Visibility = Visibility.Collapsed;
            string[] addresses = Receiver.Addresses(info.Lan);
            RefreshPanel(AddressesBox, string.Join('|', addresses), () =>
            {
                foreach (string address in addresses)
                    AddressesBox.Children.Add(Row(address, Action("Copier", () => { Clipboard.SetText(address); return Task.CompletedTask; })));
                if (addresses.Length == 0) AddressesBox.Children.Add(Label("Aucune adresse IPv4 active."));
            });
            string[] phones = discovery?.Phones() ?? [];
            NearbyPhones.Text = phones.Length == 0 ? "" : "Téléphones proches · " + string.Join(" · ", phones);
            snapshot = await receiver.Request<Snapshot>("/snapshot");
            if (!quitting) Render(snapshot);
        }
        catch (Exception error) { if (!quitting) ShowProblem(error.Message); }
        finally { polling = false; }
    }

    private void Render(Snapshot data)
    {
        Auto.IsChecked = data.Auto;
        Destination.Text = data.Folder;
        var pending = data.Batches.Where(batch => batch.Decision == "pending").ToArray();
        string requestKey = string.Join('|', data.Offers.Select(offer => offer.Id).Concat(pending.Select(batch => batch.Id)));
        RefreshPanel(Requests, requestKey, () =>
        {
            foreach (Offer offer in data.Offers)
                Requests.Children.Add(RequestCard("Appairage demandé", $"Vérifie le code {offer.Code.ToUpperInvariant()} affiché sur {offer.Name}.",
                    accept => receiver.Request<bool>("/pair/decision", new { id = offer.Id, accept })));
            foreach (Batch batch in pending)
                Requests.Children.Add(RequestCard("Demande de transfert", $"{batch.Name} · {batch.Count} fichier(s) · {Bytes(batch.Total)}",
                    accept => receiver.Request<bool>("/batch/decision", new { id = batch.Id, accept })));
            if (initialized && requestKey.Length > 0) Notify("Demande PhotoDrop", "Ouvre PhotoDrop pour consulter la demande.");
        });

        ActiveTransfers.Children.Clear();
        var active = data.Batches.Where(batch => batch.Active).ToArray();
        var now = DateTimeOffset.UtcNow;
        foreach (Batch batch in active)
        {
            long speed = samples.TryGetValue(batch.Id, out var previous)
                ? (long)(Math.Max(0, batch.Received - previous.Bytes) / Math.Max(0.1, (now - previous.Time).TotalSeconds))
                : 0;
            samples[batch.Id] = (now, batch.Received);
            var status = new StackPanel { Margin = new Thickness(0, 0, 0, 12) };
            status.Children.Add(Row(batch.Name, Action("Annuler", () =>
                receiver.Request<bool>("/batch/decision", new { id = batch.Id, cancel = true }))));
            status.Children.Add(new ProgressBar
            {
                Maximum = 1, Height = 8, Value = batch.Total > 0 ? Math.Min(1, (double)batch.Received / batch.Total) : (double)batch.Completed / batch.Count,
            });
            status.Children.Add(Label($"{batch.Completed}/{batch.Count} fichiers · {Bytes(batch.Received)} / {Bytes(batch.Total)} · {Bytes(speed)}/s"));
            ActiveTransfers.Children.Add(status);
        }
        if (active.Length == 0) ActiveTransfers.Children.Add(Label("Aucun transfert en cours."));
        foreach (string id in samples.Keys.Except(active.Select(batch => batch.Id)).ToArray()) samples.Remove(id);

        foreach (Batch batch in data.Batches.Where(batch => batch.Finished))
            if (completed.Add(batch.Id) && initialized) Notify("Transfert reçu", $"{batch.Count} fichier(s) de {batch.Name}.");
        initialized = true;

        RefreshPanel(PastTransfers, string.Join('|', data.Batches.Select(batch => $"{batch.Id}:{batch.Decision}:{batch.Completed}")), () =>
        {
            foreach (Batch batch in data.Batches)
            {
                string status = batch.Decision switch
                {
                    "pending" => "En attente", "cancelled" => "Annulé", "refused" => "Refusé",
                    _ => batch.Finished ? "Terminé" : "En cours"
                };
                PastTransfers.Children.Add(Label($"{batch.Name} · {batch.Completed}/{batch.Count} · {status} · {batch.Created.ToLocalTime():g}"));
            }
            if (data.Batches.Length == 0) PastTransfers.Children.Add(Label("Aucun transfert."));
        });
        UpdateFiles(RecentFiles, data.Files.Take(8).ToArray());
        UpdateFiles(PastFiles, data.Files);
        RefreshPanel(TrustedPhones, string.Join('|', data.Devices.Select(phone => phone.Id)), () =>
        {
            foreach (Phone phone in data.Devices)
                TrustedPhones.Children.Add(Row(phone.Name, Action("Retirer", async () =>
                {
                    if (MessageBox.Show(this, $"Retirer {phone.Name} des appareils de confiance ?", "PhotoDrop",
                            MessageBoxButton.YesNo, MessageBoxImage.Question) == MessageBoxResult.Yes)
                        await receiver.Request<bool>("/device/remove", new { id = phone.Id });
                })));
            if (data.Devices.Length == 0) TrustedPhones.Children.Add(Label("Aucun téléphone appairé."));
        });
    }

    private void UpdateFiles(StackPanel panel, ReceivedFile[] files)
    {
        RefreshPanel(panel, string.Join('|', files.Select(file => $"{file.Path}:{file.Duplicate}")), () =>
        {
            foreach (ReceivedFile file in files)
            {
                Button show = Action("Afficher", () =>
                {
                    if (!File.Exists(file.Path)) throw new IOException("Ce fichier a été déplacé ou supprimé.");
                    Process.Start(new ProcessStartInfo("explorer.exe") { Arguments = "/select,\"" + file.Path + "\"", UseShellExecute = true });
                    return Task.CompletedTask;
                });
                var row = Row($"{Path.GetFileName(file.Path)} · {Bytes(file.Size)}{(file.Duplicate ? " · Doublon" : "")}", show);
                var image = new Image { Width = 36, Height = 36, Margin = new Thickness(0, 0, 8, 0) };
                DockPanel.SetDock(image, Dock.Left);
                row.Children.Insert(1, image);
                _ = LoadThumbnail(image, file.Path);
                panel.Children.Add(row);
            }
            if (files.Length == 0) panel.Children.Add(Label("Aucun fichier reçu."));
        });
    }

    private static async Task LoadThumbnail(Image target, string path)
    {
        await ThumbnailSlots.WaitAsync();
        try { target.Source = await Task.Run(() => Thumbnail(path)); }
        finally { ThumbnailSlots.Release(); }
    }

    private static ImageSource? Thumbnail(string path)
    {
        string extension = Path.GetExtension(path).ToLowerInvariant();
        try
        {
            if (extension is ".mp4" or ".mov" or ".mkv" or ".avi" or ".heic") return ShellThumbnail.Read(path);
            if (extension is not (".png" or ".jpg" or ".jpeg" or ".gif" or ".bmp" or ".webp")) return null;
            using var stream = File.OpenRead(path);
            var image = new BitmapImage();
            image.BeginInit();
            image.StreamSource = stream;
            image.DecodePixelWidth = 72;
            image.CacheOption = BitmapCacheOption.OnLoad;
            image.EndInit();
            image.Freeze();
            return image;
        }
        catch (Exception error) when (error is IOException or NotSupportedException or ArgumentException or COMException or InvalidOperationException) { return null; }
    }

    private void RefreshPanel(StackPanel panel, string key, Action render)
    {
        if (panelKeys.TryGetValue(panel, out string? previous) && previous == key) return;
        panelKeys[panel] = key;
        panel.Children.Clear();
        render();
    }

    private Border RequestCard(string title, string detail, Func<bool, Task<bool>> command)
    {
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 7, 0, 0) };
        buttons.Children.Add(Action("Accepter", async () => { await command(true); PairCode.Visibility = Visibility.Collapsed; }));
        buttons.Children.Add(Action("Refuser", () => command(false)));
        var content = new StackPanel();
        content.Children.Add(new TextBlock { Text = title, Style = (Style)Resources["Title"] });
        content.Children.Add(Label(detail));
        content.Children.Add(buttons);
        return new Border { Child = content, Style = (Style)Resources["Panel"] };
    }

    private static TextBlock Label(string text) => new()
    {
        Text = text, TextWrapping = TextWrapping.Wrap, VerticalAlignment = VerticalAlignment.Center,
        Margin = new Thickness(0, 3, 5, 6),
    };

    private static DockPanel Row(string text, Button button)
    {
        var row = new DockPanel();
        DockPanel.SetDock(button, Dock.Right);
        row.Children.Add(button);
        row.Children.Add(Label(text));
        return row;
    }

    private Button Action(string text, Func<Task> command)
    {
        var button = new Button { Content = text };
        button.Click += async (_, _) => await Run(command);
        return button;
    }

    private async Task Run(Func<Task> command)
    {
        try
        {
            await command();
            Problem.Visibility = Visibility.Collapsed;
            await Poll();
        }
        catch (Exception error) { ShowProblem(error.Message); }
    }

    private void ShowProblem(string message)
    {
        Problem.Text = message;
        Problem.Visibility = Visibility.Visible;
    }

    private async void OpenPair(object sender, RoutedEventArgs args) => await Run(async () =>
    {
        var result = await receiver.Request<Dictionary<string, string>>("/pair/open", new { });
        string code = string.Join('-', result["code"].ToUpperInvariant().Chunk(4).Select(group => new string(group)));
        PairCode.Text = code;
        PairCode.ToolTip = "Code à saisir sur le téléphone";
        PairCode.Visibility = Visibility.Visible;
        pairUntil = DateTimeOffset.UtcNow.AddMinutes(2);
    });

    private async void Retry(object sender, RoutedEventArgs args) => await Start();
    private async void SetAuto(object sender, RoutedEventArgs args) =>
        await Run(() => receiver.Request<bool>("/settings", new { auto = Auto.IsChecked == true }));

    private async void ChooseFolder(object sender, RoutedEventArgs args)
    {
        var dialog = new OpenFolderDialog { Title = "Choisis le dossier où PhotoDrop enregistrera les fichiers." };
        if (dialog.ShowDialog(this) == true)
            await Run(() => receiver.Request<bool>("/settings", new { folder = dialog.FolderName }));
    }

    private void ShowFolder(object sender, RoutedEventArgs args)
    {
        if (snapshot == null) return;
        try { Process.Start(new ProcessStartInfo(snapshot.Folder) { UseShellExecute = true }); }
        catch (Exception error) { ShowProblem(error.Message); }
    }

    private void SetLogin(object sender, RoutedEventArgs args)
    {
        try
        {
            using var key = Registry.CurrentUser.CreateSubKey(RunKey);
            if (LaunchOnLogin.IsChecked == true)
                key.SetValue("PhotoDrop", $"\"{Environment.ProcessPath}\" --background");
            else key.DeleteValue("PhotoDrop", false);
        }
        catch (Exception error) { ShowProblem(error.Message); }
    }

    private void Notify(string title, string content) => tray.ShowBalloonTip(4500, title, content, Forms.ToolTipIcon.Info);

    private void ShowWindow()
    {
        if (quitting) return;
        Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Activate();
    }

    internal void Quit(int exitCode = 0)
    {
        quitting = true;
        timer.Stop();
        discovery?.Dispose();
        receiver.Dispose();
        tray.Visible = false;
        tray.ContextMenuStrip?.Dispose();
        tray.Dispose();
        trayIcon.Dispose();
        Application.Current.Shutdown(exitCode);
    }

    protected override void OnClosing(CancelEventArgs args)
    {
        base.OnClosing(args);
        if (!quitting) { args.Cancel = true; Hide(); }
    }

    internal bool CheckWindow() => Connection.Text.StartsWith("Démarrage", StringComparison.Ordinal)
        && PairButton.IsEnabled == false && AddressesBox.Children.Count == 0;

    private static string Bytes(long bytes) => bytes >= 1_000_000_000
        ? (bytes / 1e9).ToString("0.#", CultureInfo.CurrentCulture) + " Go"
        : bytes >= 1_000_000 ? (bytes / 1e6).ToString("0.#", CultureInfo.CurrentCulture) + " Mo"
        : bytes >= 1_000 ? (bytes / 1e3).ToString("0.#", CultureInfo.CurrentCulture) + " ko"
        : bytes.ToString(CultureInfo.CurrentCulture) + " o";
}
