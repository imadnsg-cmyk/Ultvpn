package com.nasme.desktop;

import android.content.Context;
import com.imad.library.ImadRegions;
import com.imad.library.ImadServerEntry;
import com.imad.library.ImadServerStore;
import com.imad.library.ImadSshTunnelEngine;
import kotlin.Unit;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Main NASME Desktop GUI window (Windows & Linux Mint).
 * Matches the simplicity and dark aesthetic of the NASME Android app:
 * Optimal Best-Auto defaults ON out of the box — user just clicks Connect.
 */
public final class NasmeFrame extends JFrame {

    private final Context androidContext;
    private final List<ImadServerEntry> allServers;
    private final List<ServerRow> serverRows = Collections.synchronizedList(new ArrayList<>());

    // State (Best Auto defaults out of the box)
    private volatile String selectedRegion = ""; // "" = Fastest Auto
    private volatile String pinnedIp = "";
    private volatile int tunnelPoolSize = 2;     // Optimal low-jitter 2x multipath
    private volatile boolean autoSystemProxy = true;
    private volatile NasmeComponents.Status status = NasmeComponents.Status.DISCONNECTED;
    private volatile ImadSshTunnelEngine engine;
    private volatile int socksPort = 0;
    private volatile int httpPort = 0;
    private volatile long connectedSinceMs = 0L;
    private volatile String activeServerLabel = "";
    private volatile String activeServerRegion = "";
    private volatile int activeTunnels = 0;
    private volatile int failoverCount = 0;

    private final AtomicLong totalSent = new AtomicLong(0);
    private final AtomicLong totalRecv = new AtomicLong(0);
    private long prevSent = 0;
    private long prevRecv = 0;
    private long prevSampleMs = System.currentTimeMillis();
    private long peakDownBps = 0;

    private final ExecutorService bgPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "NasmeBg");
        t.setDaemon(true);
        return t;
    });
    private final Timer uiTickTimer;
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    // Navigation
    private final CardLayout cardLayout = new CardLayout();
    private final JPanel contentPanel = new JPanel(cardLayout);
    private final List<NavTabButton> navButtons = new ArrayList<>();

    // Home UI
    private final NasmeComponents.ConnectOrbButton orbButton = new NasmeComponents.ConnectOrbButton();
    private final JLabel statusSubtitle = new JLabel("Optimized automatically — just tap Connect", SwingConstants.CENTER);
    private final NasmeComponents.PillBadge liveServersBadge = new NasmeComponents.PillBadge(
            "0 LIVE", NasmeComponents.Palette.CYAN, new Color(0x00, 0xE5, 0xFF, 28), new Color(0x00, 0xE5, 0xFF, 95));
    private final NasmeComponents.PillBadge bestAutoBadge = new NasmeComponents.PillBadge(
            "✓ Best Auto Settings Active", NasmeComponents.Palette.EMERALD,
            new Color(0x10, 0xE8, 0x9F, 32), new Color(0x10, 0xE8, 0x9F, 110));
    private final JLabel selectedServerTitle = new JLabel("Fastest Auto");
    private final JLabel selectedServerSub = new JLabel("Automatically picks the fastest nearby server");
    private final JLabel downRateLabel = new JLabel("0 B/s");
    private final JLabel upRateLabel = new JLabel("0 B/s");
    private final JLabel downTotalLabel = new JLabel("Total 0 B");
    private final JLabel upTotalLabel = new JLabel("Total 0 B");
    private final JLabel peakRateLabel = new JLabel("Peak ↓ 0 B/s");
    private final NasmeComponents.SparklinePanel sparkline = new NasmeComponents.SparklinePanel();
    private final JLabel proxyStatusLabel = new JLabel("System Proxy: Ready on Connect (" + SystemProxyHelper.platformLabel() + ")");
    private final JLabel errorBannerLabel = new JLabel("", SwingConstants.LEFT);
    private final NasmeComponents.RoundedCard errorBannerCard = new NasmeComponents.RoundedCard(
            12, new Color(0xFF, 0x52, 0x52, 32), new Color(0xFF, 0x52, 0x52, 130));

    // Servers UI
    private final JTextField searchField = new JTextField();
    private final DefaultTableModel serverTableModel;
    private final JTable serverTable;
    private final NasmeComponents.StyledButton probeBtn = new NasmeComponents.StyledButton(
            "Probe All", NasmeComponents.Palette.CYAN, NasmeComponents.Palette.BG);
    private final JLabel probeStatusLabel = new JLabel("Tap any server to pin it, or use Auto.");

    // Speed Test UI
    private final NasmeComponents.SpeedGaugePanel speedGauge = new NasmeComponents.SpeedGaugePanel();
    private final NasmeComponents.StyledButton startSpeedBtn = new NasmeComponents.StyledButton(
            "Start Speed Test", NasmeComponents.Palette.CYAN, NasmeComponents.Palette.BG);
    private final JLabel stPingVal = new JLabel("—");
    private final JLabel stJitterVal = new JLabel("—");
    private final JLabel stDlVal = new JLabel("—");
    private final JLabel stUlVal = new JLabel("—");
    private final JLabel stExitLabel = new JLabel("Ready to measure speed");
    private final JTextArea stHistoryArea = new JTextArea(4, 30);

    // Settings UI
    private final JCheckBox systemProxyCheck = new JCheckBox("Auto-route browser & apps (System Proxy)", true);
    private final JComboBox<String> regionCombo = new JComboBox<>();
    private final JSlider poolSlider = new JSlider(1, 6, 2);
    private final JLabel poolValLabel = new JLabel("2x (Best Auto)");
    private final JTextArea logArea = new JTextArea(8, 30);
    private final NasmeComponents.PillBadge settingsModeBadge = new NasmeComponents.PillBadge(
            "ON", NasmeComponents.Palette.EMERALD, new Color(0x10, 0xE8, 0x9F, 32), new Color(0x10, 0xE8, 0x9F, 110));
    private final NasmeComponents.StyledButton resetBestBtn = new NasmeComponents.StyledButton(
            "Reset to Best", NasmeComponents.Palette.EMERALD, NasmeComponents.Palette.BG);
    private final JLabel httpProxyText = new JLabel("http://127.0.0.1:—");
    private final JLabel socksProxyText = new JLabel("socks5h://127.0.0.1:—");
    private JPanel advancedPanel;
    private JLabel advancedArrow;

    private TrayIcon trayIcon;
    private MenuItem trayToggleItem;

    private static final class ServerRow {
        final ImadServerEntry entry;
        volatile int latencyMs;
        volatile boolean online;

        ServerRow(ImadServerEntry entry) {
            this.entry = entry;
            this.latencyMs = entry.getLatencyMs();
            this.online = entry.getOnline();
        }
    }

    public NasmeFrame(Context context, List<ImadServerEntry> loadedServers) {
        super("NASME — Fast One-Tap VPN");
        this.androidContext = context;
        this.allServers = new ArrayList<>(loadedServers);
        for (ImadServerEntry e : loadedServers) {
            serverRows.add(new ServerRow(e));
        }

        // Window icon
        Image iconImg = NasmeIconGenerator.createIcon(256);
        setIconImage(iconImg);

        // Configure table model early
        serverTableModel = new DefaultTableModel(new String[]{"Region", "IP", "Latency"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) { return false; }
        };
        serverTable = new JTable(serverTableModel);

        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                shutdownAndExit();
            }
        });

        setSize(440, 740);
        setMinimumSize(new Dimension(400, 650));
        setLocationRelativeTo(null);
        getContentPane().setBackground(NasmeComponents.Palette.BG);
        setLayout(new BorderLayout());

        contentPanel.setBackground(NasmeComponents.Palette.BG);
        contentPanel.add(buildHomeTab(), "HOME");
        contentPanel.add(buildServersTab(), "SERVERS");
        contentPanel.add(buildSpeedTab(), "SPEED");
        contentPanel.add(buildSettingsTab(), "SETTINGS");

        add(contentPanel, BorderLayout.CENTER);
        add(buildBottomNav(), BorderLayout.SOUTH);

        liveServersBadge.setText(allServers.size() + " LIVE");
        refreshRegionCombo();
        refreshServerTable();
        updateBestAutoIndicator();
        setupTray(iconImg);

        uiTickTimer = new Timer(1000, e -> onUiTick());
        uiTickTimer.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { SystemProxyHelper.restoreProxy(); } catch (Throwable ignored) {}
            try { if (engine != null) engine.stop(); } catch (Throwable ignored) {}
        }));

        appendLog("NASME", "Ready with " + allServers.size() + " embedded Imadlibrary servers (Best Auto ON).");
    }

    // ── Tabs ────────────────────────────────────────────────────────────────────

    private JPanel buildHomeTab() {
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(NasmeComponents.Palette.BG);
        root.setBorder(new EmptyBorder(16, 20, 10, 20));

        // Top Header
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        JLabel brand = new JLabel("NASME");
        brand.setFont(NasmeComponents.uiFont(Font.BOLD, 24f));
        brand.setForeground(NasmeComponents.Palette.TEXT);
        header.add(brand, BorderLayout.WEST);
        header.add(liveServersBadge, BorderLayout.EAST);

        // Subtitle + Best Auto Pill
        JPanel topStack = new JPanel();
        topStack.setOpaque(false);
        topStack.setLayout(new BoxLayout(topStack, BoxLayout.Y_AXIS));
        topStack.add(header);
        topStack.add(Box.createVerticalStrut(4));
        statusSubtitle.setFont(NasmeComponents.uiFont(Font.PLAIN, 12.5f));
        statusSubtitle.setForeground(NasmeComponents.Palette.MUTED);
        statusSubtitle.setAlignmentX(Component.CENTER_ALIGNMENT);
        topStack.add(statusSubtitle);
        topStack.add(Box.createVerticalStrut(8));

        JPanel pillWrap = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        pillWrap.setOpaque(false);
        bestAutoBadge.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        bestAutoBadge.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (!isBestAuto()) applyBestAuto();
            }
        });
        pillWrap.add(bestAutoBadge);
        topStack.add(pillWrap);

        // Error Banner (hidden by default)
        errorBannerCard.setLayout(new BorderLayout());
        errorBannerCard.setBorder(new EmptyBorder(8, 12, 8, 12));
        errorBannerLabel.setFont(NasmeComponents.uiFont(Font.PLAIN, 11.5f));
        errorBannerLabel.setForeground(NasmeComponents.Palette.RED);
        errorBannerCard.add(errorBannerLabel, BorderLayout.CENTER);
        errorBannerCard.setVisible(false);
        JPanel errWrap = new JPanel(new BorderLayout());
        errWrap.setOpaque(false);
        errWrap.setBorder(new EmptyBorder(8, 0, 0, 0));
        errWrap.add(errorBannerCard, BorderLayout.CENTER);
        topStack.add(errWrap);

        root.add(topStack, BorderLayout.NORTH);

        // Center body
        JPanel center = new JPanel();
        center.setOpaque(false);
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));

        JPanel orbWrap = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 6));
        orbWrap.setOpaque(false);
        orbButton.addActionListener(e -> toggleConnect());
        orbWrap.add(orbButton);
        center.add(orbWrap);

        // Server Selector Card
        NasmeComponents.RoundedCard serverCard = new NasmeComponents.RoundedCard(
                16, NasmeComponents.Palette.CARD, NasmeComponents.Palette.BORDER);
        serverCard.setLayout(new BorderLayout(10, 0));
        serverCard.setBorder(new EmptyBorder(12, 16, 12, 16));
        serverCard.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        serverCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 68));
        JPanel serverText = new JPanel();
        serverText.setOpaque(false);
        serverText.setLayout(new BoxLayout(serverText, BoxLayout.Y_AXIS));
        selectedServerTitle.setFont(NasmeComponents.uiFont(Font.BOLD, 14.5f));
        selectedServerTitle.setForeground(NasmeComponents.Palette.TEXT);
        selectedServerSub.setFont(NasmeComponents.uiFont(Font.PLAIN, 11.5f));
        selectedServerSub.setForeground(NasmeComponents.Palette.MUTED);
        serverText.add(selectedServerTitle);
        serverText.add(Box.createVerticalStrut(2));
        serverText.add(selectedServerSub);
        JLabel arrow = new JLabel("›");
        arrow.setFont(NasmeComponents.uiFont(Font.BOLD, 22f));
        arrow.setForeground(NasmeComponents.Palette.MUTED);
        serverCard.add(serverText, BorderLayout.CENTER);
        serverCard.add(arrow, BorderLayout.EAST);
        serverCard.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) { switchTab("SERVERS"); }
        });
        center.add(serverCard);
        center.add(Box.createVerticalStrut(12));

        // Live Throughput Card
        NasmeComponents.RoundedCard tpCard = new NasmeComponents.RoundedCard(
                16, NasmeComponents.Palette.CARD, NasmeComponents.Palette.BORDER);
        tpCard.setLayout(new BorderLayout(0, 10));
        tpCard.setBorder(new EmptyBorder(14, 16, 14, 16));
        tpCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 195));

        JPanel tpHead = new JPanel(new BorderLayout());
        tpHead.setOpaque(false);
        JLabel tpTitle = new JLabel("⚡ LIVE THROUGHPUT");
        tpTitle.setFont(NasmeComponents.uiFont(Font.BOLD, 11f));
        tpTitle.setForeground(NasmeComponents.Palette.CYAN);
        peakRateLabel.setFont(NasmeComponents.uiFont(Font.PLAIN, 11f));
        peakRateLabel.setForeground(NasmeComponents.Palette.MUTED);
        tpHead.add(tpTitle, BorderLayout.WEST);
        tpHead.add(peakRateLabel, BorderLayout.EAST);

        JPanel ratesGrid = new JPanel(new GridLayout(1, 2, 10, 0));
        ratesGrid.setOpaque(false);
        ratesGrid.add(buildStatBox("↓ Download", downRateLabel, downTotalLabel, NasmeComponents.Palette.CYAN));
        ratesGrid.add(buildStatBox("↑ Upload", upRateLabel, upTotalLabel, NasmeComponents.Palette.SKY));

        tpCard.add(tpHead, BorderLayout.NORTH);
        tpCard.add(ratesGrid, BorderLayout.CENTER);
        tpCard.add(sparkline, BorderLayout.SOUTH);
        center.add(tpCard);
        center.add(Box.createVerticalStrut(10));

        // Quick Shortcut Row (System Proxy status + Speed Test)
        JPanel quickRow = new JPanel(new GridLayout(1, 2, 10, 0));
        quickRow.setOpaque(false);
        quickRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 56));

        NasmeComponents.RoundedCard proxyCard = new NasmeComponents.RoundedCard(
                14, NasmeComponents.Palette.CARD, NasmeComponents.Palette.BORDER);
        proxyCard.setLayout(new BorderLayout());
        proxyCard.setBorder(new EmptyBorder(10, 12, 10, 12));
        proxyStatusLabel.setFont(NasmeComponents.uiFont(Font.PLAIN, 11f));
        proxyStatusLabel.setForeground(NasmeComponents.Palette.MUTED);
        proxyCard.add(proxyStatusLabel, BorderLayout.CENTER);

        NasmeComponents.RoundedCard speedShortcut = new NasmeComponents.RoundedCard(
                14, NasmeComponents.Palette.CARD, new Color(0x00, 0xE5, 0xFF, 90));
        speedShortcut.setLayout(new BorderLayout());
        speedShortcut.setBorder(new EmptyBorder(10, 12, 10, 12));
        speedShortcut.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        JLabel spLbl = new JLabel("Speed Test  ›", SwingConstants.CENTER);
        spLbl.setFont(NasmeComponents.uiFont(Font.BOLD, 12.5f));
        spLbl.setForeground(NasmeComponents.Palette.CYAN);
        speedShortcut.add(spLbl, BorderLayout.CENTER);
        speedShortcut.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) { switchTab("SPEED"); }
        });

        quickRow.add(proxyCard);
        quickRow.add(speedShortcut);
        center.add(quickRow);

        root.add(center, BorderLayout.CENTER);

        // Developer credit
        JLabel credit = new JLabel("تطوير: عماد الدين النسمة • NASME Engine", SwingConstants.CENTER);
        credit.setFont(NasmeComponents.uiFont(Font.PLAIN, 11f));
        credit.setForeground(new Color(0x8D, 0x9F, 0xBC, 170));
        credit.setBorder(new EmptyBorder(10, 0, 2, 0));
        root.add(credit, BorderLayout.SOUTH);

        return root;
    }

    private JPanel buildStatBox(String label, JLabel value, JLabel sub, Color accent) {
        NasmeComponents.RoundedCard box = new NasmeComponents.RoundedCard(
                12, NasmeComponents.Palette.CARD_HIGH, null);
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBorder(new EmptyBorder(9, 11, 9, 11));
        JLabel l = new JLabel(label);
        l.setFont(NasmeComponents.uiFont(Font.PLAIN, 11f));
        l.setForeground(accent);
        value.setFont(NasmeComponents.uiFont(Font.BOLD, 16f));
        value.setForeground(NasmeComponents.Palette.TEXT);
        sub.setFont(NasmeComponents.uiFont(Font.PLAIN, 10.5f));
        sub.setForeground(NasmeComponents.Palette.MUTED);
        box.add(l);
        box.add(Box.createVerticalStrut(3));
        box.add(value);
        box.add(sub);
        return box;
    }

    private JPanel buildServersTab() {
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBackground(NasmeComponents.Palette.BG);
        root.setBorder(new EmptyBorder(16, 18, 12, 18));

        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));

        JPanel headRow = new JPanel(new BorderLayout());
        headRow.setOpaque(false);
        JLabel title = new JLabel("Servers");
        title.setFont(NasmeComponents.uiFont(Font.BOLD, 22f));
        title.setForeground(NasmeComponents.Palette.TEXT);
        probeBtn.setPreferredSize(new Dimension(108, 34));
        probeBtn.addActionListener(e -> runServerProbe());
        headRow.add(title, BorderLayout.WEST);
        headRow.add(probeBtn, BorderLayout.EAST);

        probeStatusLabel.setFont(NasmeComponents.uiFont(Font.PLAIN, 11.5f));
        probeStatusLabel.setForeground(NasmeComponents.Palette.MUTED);
        probeStatusLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel searchRow = new JPanel(new BorderLayout(8, 0));
        searchRow.setOpaque(false);
        searchField.setBackground(NasmeComponents.Palette.CARD);
        searchField.setForeground(NasmeComponents.Palette.TEXT);
        searchField.setCaretColor(NasmeComponents.Palette.CYAN);
        searchField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(NasmeComponents.Palette.BORDER, 1, true),
                new EmptyBorder(7, 10, 7, 10)));
        searchField.setToolTipText("Search by country or IP...");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { refreshServerTable(); }
            public void removeUpdate(DocumentEvent e) { refreshServerTable(); }
            public void changedUpdate(DocumentEvent e) { refreshServerTable(); }
        });
        NasmeComponents.StyledButton autoBtn = new NasmeComponents.StyledButton(
                "Use Auto", NasmeComponents.Palette.EMERALD, NasmeComponents.Palette.BG);
        autoBtn.setPreferredSize(new Dimension(96, 36));
        autoBtn.addActionListener(e -> {
            selectedRegion = "";
            pinnedIp = "";
            refreshRegionCombo();
            updateBestAutoIndicator();
            updateSelectedServerCard();
            switchTab("HOME");
        });
        searchRow.add(searchField, BorderLayout.CENTER);
        searchRow.add(autoBtn, BorderLayout.EAST);

        top.add(headRow);
        top.add(Box.createVerticalStrut(4));
        top.add(probeStatusLabel);
        top.add(Box.createVerticalStrut(10));
        top.add(searchRow);
        root.add(top, BorderLayout.NORTH);

        // Dark table styling
        serverTable.setBackground(NasmeComponents.Palette.CARD);
        serverTable.setForeground(NasmeComponents.Palette.TEXT);
        serverTable.setSelectionBackground(new Color(0x00, 0xE5, 0xFF, 55));
        serverTable.setSelectionForeground(NasmeComponents.Palette.TEXT);
        serverTable.setGridColor(NasmeComponents.Palette.BORDER);
        serverTable.setRowHeight(34);
        serverTable.setShowVerticalLines(false);
        serverTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        serverTable.getTableHeader().setBackground(NasmeComponents.Palette.SURFACE);
        serverTable.getTableHeader().setForeground(NasmeComponents.Palette.MUTED);
        serverTable.getTableHeader().setFont(NasmeComponents.uiFont(Font.BOLD, 12f));
        serverTable.setFont(NasmeComponents.uiFont(Font.PLAIN, 12.5f));

        DefaultTableCellRenderer latRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value,
                                                           boolean isSelected, boolean hasFocus, int row, int col) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, col);
                String txt = String.valueOf(value);
                if (txt.endsWith("ms")) {
                    try {
                        int ms = Integer.parseInt(txt.replace("ms", "").trim());
                        c.setForeground(ms <= 60 ? NasmeComponents.Palette.EMERALD
                                : (ms <= 160 ? NasmeComponents.Palette.AMBER : NasmeComponents.Palette.RED));
                    } catch (Exception ex) {
                        c.setForeground(NasmeComponents.Palette.MUTED);
                    }
                } else {
                    c.setForeground(NasmeComponents.Palette.MUTED);
                }
                setHorizontalAlignment(RIGHT);
                return c;
            }
        };
        serverTable.getColumnModel().getColumn(2).setCellRenderer(latRenderer);
        serverTable.getColumnModel().getColumn(2).setPreferredWidth(70);

        serverTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int row = serverTable.getSelectedRow();
                if (row < 0) return;
                String ip = String.valueOf(serverTableModel.getValueAt(row, 1));
                for (ServerRow sr : serverRows) {
                    if (sr.entry.getIp().equals(ip)) {
                        selectedRegion = sr.entry.getRegion();
                        pinnedIp = sr.entry.getIp();
                        updateBestAutoIndicator();
                        updateSelectedServerCard();
                        appendLog("SERVER", "Pinned " + ImadRegions.INSTANCE.regionName(selectedRegion) + " (" + pinnedIp + ")");
                        switchTab("HOME");
                        break;
                    }
                }
            }
        });

        JScrollPane sp = new JScrollPane(serverTable);
        sp.getViewport().setBackground(NasmeComponents.Palette.CARD);
        sp.setBorder(BorderFactory.createLineBorder(NasmeComponents.Palette.BORDER, 1, true));
        root.add(sp, BorderLayout.CENTER);
        return root;
    }

    private JPanel buildSpeedTab() {
        JPanel root = new JPanel();
        root.setBackground(NasmeComponents.Palette.BG);
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
        root.setBorder(new EmptyBorder(16, 20, 12, 20));

        JLabel title = new JLabel("Speed Test");
        title.setFont(NasmeComponents.uiFont(Font.BOLD, 22f));
        title.setForeground(NasmeComponents.Palette.TEXT);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        root.add(title);
        root.add(Box.createVerticalStrut(4));

        stExitLabel.setFont(NasmeComponents.uiFont(Font.PLAIN, 12f));
        stExitLabel.setForeground(NasmeComponents.Palette.MUTED);
        stExitLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        root.add(stExitLabel);
        root.add(Box.createVerticalStrut(12));

        NasmeComponents.RoundedCard gaugeCard = new NasmeComponents.RoundedCard(
                18, NasmeComponents.Palette.CARD, NasmeComponents.Palette.BORDER);
        gaugeCard.setLayout(new BorderLayout());
        gaugeCard.setBorder(new EmptyBorder(14, 14, 16, 14));
        gaugeCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 240));
        gaugeCard.add(speedGauge, BorderLayout.CENTER);

        JPanel btnWrap = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 4));
        btnWrap.setOpaque(false);
        startSpeedBtn.setPreferredSize(new Dimension(190, 40));
        startSpeedBtn.addActionListener(e -> runSpeedTest());
        btnWrap.add(startSpeedBtn);
        gaugeCard.add(btnWrap, BorderLayout.SOUTH);
        gaugeCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        root.add(gaugeCard);
        root.add(Box.createVerticalStrut(12));

        JPanel grid = new JPanel(new GridLayout(2, 2, 10, 10));
        grid.setOpaque(false);
        grid.setMaximumSize(new Dimension(Integer.MAX_VALUE, 140));
        grid.add(buildMetricTile("PING", stPingVal, NasmeComponents.Palette.EMERALD));
        grid.add(buildMetricTile("JITTER", stJitterVal, NasmeComponents.Palette.AMBER));
        grid.add(buildMetricTile("DOWNLOAD", stDlVal, NasmeComponents.Palette.CYAN));
        grid.add(buildMetricTile("UPLOAD", stUlVal, NasmeComponents.Palette.SKY));
        grid.setAlignmentX(Component.LEFT_ALIGNMENT);
        root.add(grid);
        root.add(Box.createVerticalStrut(14));

        JLabel histTitle = new JLabel("Recent Tests");
        histTitle.setFont(NasmeComponents.uiFont(Font.BOLD, 13f));
        histTitle.setForeground(NasmeComponents.Palette.TEXT);
        histTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        root.add(histTitle);
        root.add(Box.createVerticalStrut(6));

        stHistoryArea.setEditable(false);
        stHistoryArea.setBackground(NasmeComponents.Palette.CARD);
        stHistoryArea.setForeground(NasmeComponents.Palette.MUTED);
        stHistoryArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        stHistoryArea.setBorder(new EmptyBorder(8, 10, 8, 10));
        stHistoryArea.setText("No tests run yet.");
        JScrollPane hScroll = new JScrollPane(stHistoryArea);
        hScroll.setBorder(BorderFactory.createLineBorder(NasmeComponents.Palette.BORDER, 1, true));
        hScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        root.add(hScroll);

        return root;
    }

    private JPanel buildMetricTile(String label, JLabel value, Color accent) {
        NasmeComponents.RoundedCard c = new NasmeComponents.RoundedCard(
                14, NasmeComponents.Palette.CARD, NasmeComponents.Palette.BORDER);
        c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
        c.setBorder(new EmptyBorder(10, 14, 10, 14));
        JLabel l = new JLabel(label);
        l.setFont(NasmeComponents.uiFont(Font.BOLD, 10.5f));
        l.setForeground(accent);
        value.setFont(NasmeComponents.uiFont(Font.BOLD, 20f));
        value.setForeground(NasmeComponents.Palette.TEXT);
        c.add(l);
        c.add(Box.createVerticalStrut(4));
        c.add(value);
        return c;
    }

    private JPanel buildSettingsTab() {
        JPanel inner = new JPanel();
        inner.setBackground(NasmeComponents.Palette.BG);
        inner.setLayout(new BoxLayout(inner, BoxLayout.Y_AXIS));
        inner.setBorder(new EmptyBorder(16, 20, 16, 20));

        JLabel title = new JLabel("Settings");
        title.setFont(NasmeComponents.uiFont(Font.BOLD, 22f));
        title.setForeground(NasmeComponents.Palette.TEXT);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        inner.add(title);

        JLabel sub = new JLabel("Everything is already tuned to Best Auto — just click Connect");
        sub.setFont(NasmeComponents.uiFont(Font.PLAIN, 12f));
        sub.setForeground(NasmeComponents.Palette.MUTED);
        sub.setAlignmentX(Component.LEFT_ALIGNMENT);
        inner.add(sub);
        inner.add(Box.createVerticalStrut(14));

        // Best Auto Card
        NasmeComponents.RoundedCard autoCard = new NasmeComponents.RoundedCard(
                16, NasmeComponents.Palette.CARD, new Color(0x10, 0xE8, 0x9F, 120));
        autoCard.setLayout(new BorderLayout(10, 0));
        autoCard.setBorder(new EmptyBorder(14, 14, 14, 14));
        autoCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 76));
        JPanel autoText = new JPanel();
        autoText.setOpaque(false);
        autoText.setLayout(new BoxLayout(autoText, BoxLayout.Y_AXIS));
        JLabel aTitle = new JLabel("Best Auto Mode");
        aTitle.setFont(NasmeComponents.uiFont(Font.BOLD, 14f));
        aTitle.setForeground(NasmeComponents.Palette.TEXT);
        JLabel aSub = new JLabel("Fastest server • 2x low-jitter pool • Auto proxy");
        aSub.setFont(NasmeComponents.uiFont(Font.PLAIN, 11.5f));
        aSub.setForeground(NasmeComponents.Palette.MUTED);
        autoText.add(aTitle);
        autoText.add(Box.createVerticalStrut(2));
        autoText.add(aSub);
        JPanel autoRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        autoRight.setOpaque(false);
        resetBestBtn.setPreferredSize(new Dimension(112, 34));
        resetBestBtn.addActionListener(e -> applyBestAuto());
        autoRight.add(settingsModeBadge);
        autoRight.add(resetBestBtn);
        autoCard.add(autoText, BorderLayout.CENTER);
        autoCard.add(autoRight, BorderLayout.EAST);
        autoCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        inner.add(autoCard);
        inner.add(Box.createVerticalStrut(12));

        // System Proxy Card (works on Windows & Linux Mint)
        NasmeComponents.RoundedCard proxyCard = new NasmeComponents.RoundedCard(
                16, NasmeComponents.Palette.CARD, NasmeComponents.Palette.BORDER);
        proxyCard.setLayout(new BoxLayout(proxyCard, BoxLayout.Y_AXIS));
        proxyCard.setBorder(new EmptyBorder(12, 14, 12, 14));
        proxyCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 125));
        systemProxyCheck.setOpaque(false);
        systemProxyCheck.setForeground(NasmeComponents.Palette.TEXT);
        systemProxyCheck.setFont(NasmeComponents.uiFont(Font.BOLD, 12.5f));
        systemProxyCheck.setFocusPainted(false);
        systemProxyCheck.addActionListener(e -> {
            autoSystemProxy = systemProxyCheck.isSelected();
            if (!autoSystemProxy) {
                SystemProxyHelper.restoreProxy();
            } else if (status == NasmeComponents.Status.CONNECTED && httpPort > 0) {
                SystemProxyHelper.enableProxy(httpPort, socksPort);
            }
            updateProxyLabel();
        });
        JLabel pHint = new JLabel("OS: " + SystemProxyHelper.platformLabel() + " — automatically restores on Disconnect/Exit");
        pHint.setFont(NasmeComponents.uiFont(Font.PLAIN, 11f));
        pHint.setForeground(NasmeComponents.Palette.MUTED);

        JPanel copyRow1 = buildProxyCopyRow(httpProxyText, () -> copyToClipboard(httpProxyText.getText()));
        JPanel copyRow2 = buildProxyCopyRow(socksProxyText, () -> copyToClipboard(socksProxyText.getText()));

        proxyCard.add(systemProxyCheck);
        proxyCard.add(Box.createVerticalStrut(2));
        proxyCard.add(pHint);
        proxyCard.add(Box.createVerticalStrut(8));
        proxyCard.add(copyRow1);
        proxyCard.add(Box.createVerticalStrut(4));
        proxyCard.add(copyRow2);
        proxyCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        inner.add(proxyCard);
        inner.add(Box.createVerticalStrut(12));

        // Collapsible Advanced Settings Toggle (collapsed by default!)
        NasmeComponents.RoundedCard advToggle = new NasmeComponents.RoundedCard(
                14, NasmeComponents.Palette.CARD, NasmeComponents.Palette.BORDER);
        advToggle.setLayout(new BorderLayout());
        advToggle.setBorder(new EmptyBorder(12, 14, 12, 14));
        advToggle.setMaximumSize(new Dimension(Integer.MAX_VALUE, 54));
        advToggle.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        JLabel advTitle = new JLabel("Advanced Settings (Optional)");
        advTitle.setFont(NasmeComponents.uiFont(Font.BOLD, 13f));
        advTitle.setForeground(NasmeComponents.Palette.TEXT);
        advancedArrow = new JLabel("▾");
        advancedArrow.setFont(NasmeComponents.uiFont(Font.BOLD, 16f));
        advancedArrow.setForeground(NasmeComponents.Palette.MUTED);
        advToggle.add(advTitle, BorderLayout.WEST);
        advToggle.add(advancedArrow, BorderLayout.EAST);
        advToggle.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                boolean next = !advancedPanel.isVisible();
                advancedPanel.setVisible(next);
                advancedArrow.setText(next ? "▴" : "▾");
                inner.revalidate();
            }
        });
        advToggle.setAlignmentX(Component.LEFT_ALIGNMENT);
        inner.add(advToggle);
        inner.add(Box.createVerticalStrut(8));

        // Collapsible Advanced Content
        advancedPanel = new JPanel();
        advancedPanel.setOpaque(false);
        advancedPanel.setLayout(new BoxLayout(advancedPanel, BoxLayout.Y_AXIS));
        advancedPanel.setVisible(false);

        NasmeComponents.RoundedCard advCard = new NasmeComponents.RoundedCard(
                14, NasmeComponents.Palette.CARD, NasmeComponents.Palette.BORDER);
        advCard.setLayout(new BoxLayout(advCard, BoxLayout.Y_AXIS));
        advCard.setBorder(new EmptyBorder(12, 14, 12, 14));
        advCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 155));

        JLabel regLbl = new JLabel("Preferred Region");
        regLbl.setFont(NasmeComponents.uiFont(Font.BOLD, 12f));
        regLbl.setForeground(NasmeComponents.Palette.TEXT);
        regionCombo.setBackground(NasmeComponents.Palette.CARD_HIGH);
        regionCombo.setForeground(NasmeComponents.Palette.TEXT);
        regionCombo.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        regionCombo.addActionListener(e -> {
            Object sel = regionCombo.getSelectedItem();
            if (sel == null) return;
            String s = String.valueOf(sel);
            if (s.startsWith("AUTO")) {
                selectedRegion = "";
                pinnedIp = "";
            } else if (s.contains(" - ")) {
                selectedRegion = s.substring(0, s.indexOf(" - ")).trim();
                pinnedIp = "";
            }
            updateBestAutoIndicator();
            updateSelectedServerCard();
        });

        JPanel poolHead = new JPanel(new BorderLayout());
        poolHead.setOpaque(false);
        JLabel pLbl = new JLabel("Parallel Tunnels");
        pLbl.setFont(NasmeComponents.uiFont(Font.BOLD, 12f));
        pLbl.setForeground(NasmeComponents.Palette.TEXT);
        poolValLabel.setFont(NasmeComponents.uiFont(Font.BOLD, 12f));
        poolValLabel.setForeground(NasmeComponents.Palette.CYAN);
        poolHead.add(pLbl, BorderLayout.WEST);
        poolHead.add(poolValLabel, BorderLayout.EAST);

        poolSlider.setOpaque(false);
        poolSlider.setMajorTickSpacing(1);
        poolSlider.setPaintTicks(true);
        poolSlider.addChangeListener(e -> {
            tunnelPoolSize = poolSlider.getValue();
            poolValLabel.setText(tunnelPoolSize + "x" + (tunnelPoolSize == 2 ? " (Best Auto)" : ""));
            updateBestAutoIndicator();
        });

        advCard.add(regLbl);
        advCard.add(Box.createVerticalStrut(4));
        advCard.add(regionCombo);
        advCard.add(Box.createVerticalStrut(12));
        advCard.add(poolHead);
        advCard.add(poolSlider);
        advancedPanel.add(advCard);
        advancedPanel.add(Box.createVerticalStrut(10));

        JLabel logTitle = new JLabel("Tunnel Logs");
        logTitle.setFont(NasmeComponents.uiFont(Font.BOLD, 12.5f));
        logTitle.setForeground(NasmeComponents.Palette.TEXT);
        logTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        advancedPanel.add(logTitle);
        advancedPanel.add(Box.createVerticalStrut(4));

        logArea.setEditable(false);
        logArea.setBackground(new Color(0x06, 0x0A, 0x13));
        logArea.setForeground(NasmeComponents.Palette.MUTED);
        logArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setPreferredSize(new Dimension(360, 160));
        logScroll.setBorder(BorderFactory.createLineBorder(NasmeComponents.Palette.BORDER, 1, true));
        advancedPanel.add(logScroll);

        advancedPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        inner.add(advancedPanel);
        inner.add(Box.createVerticalStrut(14));

        // Attribution Card
        NasmeComponents.RoundedCard devCard = new NasmeComponents.RoundedCard(
                14, NasmeComponents.Palette.CARD, new Color(0x00, 0xE5, 0xFF, 80));
        devCard.setLayout(new BoxLayout(devCard, BoxLayout.Y_AXIS));
        devCard.setBorder(new EmptyBorder(12, 14, 12, 14));
        devCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 70));
        JLabel d1 = new JLabel("NASME Desktop");
        d1.setFont(NasmeComponents.uiFont(Font.BOLD, 14f));
        d1.setForeground(NasmeComponents.Palette.CYAN);
        d1.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel d2 = new JLabel("تطوير المهندس عماد الدين النسمة");
        d2.setFont(NasmeComponents.uiFont(Font.PLAIN, 12f));
        d2.setForeground(NasmeComponents.Palette.TEXT);
        d2.setAlignmentX(Component.CENTER_ALIGNMENT);
        devCard.add(d1);
        devCard.add(Box.createVerticalStrut(2));
        devCard.add(d2);
        devCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        inner.add(devCard);

        JScrollPane scroll = new JScrollPane(inner);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.getViewport().setBackground(NasmeComponents.Palette.BG);
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setBackground(NasmeComponents.Palette.BG);
        wrap.add(scroll, BorderLayout.CENTER);
        return wrap;
    }

    private JPanel buildProxyCopyRow(JLabel textLabel, Runnable onCopy) {
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setOpaque(false);
        textLabel.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
        textLabel.setForeground(NasmeComponents.Palette.CYAN);
        NasmeComponents.StyledButton copyBtn = new NasmeComponents.StyledButton(
                "Copy", NasmeComponents.Palette.CARD_HIGH, NasmeComponents.Palette.TEXT);
        copyBtn.setPreferredSize(new Dimension(64, 24));
        copyBtn.setFont(NasmeComponents.uiFont(Font.BOLD, 11f));
        copyBtn.addActionListener(e -> onCopy.run());
        row.add(textLabel, BorderLayout.CENTER);
        row.add(copyBtn, BorderLayout.EAST);
        return row;
    }

    private JPanel buildBottomNav() {
        JPanel bar = new JPanel(new GridLayout(1, 4, 4, 0));
        bar.setBackground(NasmeComponents.Palette.SURFACE);
        bar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, NasmeComponents.Palette.BORDER),
                new EmptyBorder(6, 8, 8, 8)));

        String[][] items = {
                {"HOME", "Home"},
                {"SERVERS", "Servers"},
                {"SPEED", "Speed"},
                {"SETTINGS", "Settings"}
        };
        for (String[] it : items) {
            NavTabButton b = new NavTabButton(it[0], it[1]);
            b.addActionListener(e -> switchTab(it[0]));
            navButtons.add(b);
            bar.add(b);
        }
        switchTab("HOME");
        return bar;
    }

    private void switchTab(String key) {
        cardLayout.show(contentPanel, key);
        for (NavTabButton b : navButtons) {
            b.setActive(b.key.equals(key));
        }
    }

    private static final class NavTabButton extends NasmeComponents.StyledButton {
        final String key;

        NavTabButton(String key, String label) {
            super(label, NasmeComponents.Palette.SURFACE, NasmeComponents.Palette.MUTED);
            this.key = key;
            setPreferredSize(new Dimension(80, 38));
        }

        void setActive(boolean active) {
            if (active) {
                setBgColor(new Color(0x00, 0xE5, 0xFF, 32));
                setForeground(NasmeComponents.Palette.CYAN);
            } else {
                setBgColor(NasmeComponents.Palette.SURFACE);
                setForeground(NasmeComponents.Palette.MUTED);
            }
        }
    }

    // ── VPN Engine Control ──────────────────────────────────────────────────────

    private void toggleConnect() {
        if (status == NasmeComponents.Status.CONNECTED
                || status == NasmeComponents.Status.CONNECTING
                || status == NasmeComponents.Status.RECONNECTING) {
            disconnectTunnel();
        } else if (status == NasmeComponents.Status.DISCONNECTED || status == NasmeComponents.Status.ERROR) {
            connectTunnel();
        }
    }

    private void connectTunnel() {
        errorBannerCard.setVisible(false);
        setStatus(NasmeComponents.Status.CONNECTING, "Finding the fastest server for you...");
        sparkline.clearSamples();
        peakDownBps = 0;
        prevSent = 0;
        prevRecv = 0;
        totalSent.set(0);
        totalRecv.set(0);
        prevSampleMs = System.currentTimeMillis();
        socksPort = 0;
        httpPort = 0;
        activeTunnels = 0;
        failoverCount = 0;

        final String reg = selectedRegion;
        final String pin = pinnedIp;
        final int pool = tunnelPoolSize;

        bgPool.submit(() -> {
            try {
                ImadSshTunnelEngine eng = new ImadSshTunnelEngine(
                        androidContext,
                        sock -> true,
                        true,
                        port -> {
                            socksPort = port;
                            SwingUtilities.invokeLater(() -> {
                                socksProxyText.setText("socks5h://127.0.0.1:" + port);
                                connectedSinceMs = System.currentTimeMillis();
                                setStatus(NasmeComponents.Status.CONNECTED, "Connected • Fast & encrypted (" + pool + "x auto)");
                                updateSelectedServerCard();
                                updateProxyLabel();
                            });
                            return Unit.INSTANCE;
                        },
                        port -> {
                            httpPort = port;
                            if (autoSystemProxy) {
                                boolean ok = SystemProxyHelper.enableProxy(port, socksPort);
                                appendLog("PROXY", ok
                                        ? "System proxy enabled on 127.0.0.1:" + port + " (" + SystemProxyHelper.platformLabel() + ")"
                                        : "HTTP proxy ready at http://127.0.0.1:" + port + " (set manually if needed)");
                            }
                            SwingUtilities.invokeLater(() -> {
                                httpProxyText.setText("http://127.0.0.1:" + port);
                                updateProxyLabel();
                            });
                            return Unit.INSTANCE;
                        },
                        (entry, handshakeMs) -> {
                            activeServerRegion = entry.getRegion();
                            activeServerLabel = ImadRegions.INSTANCE.regionName(entry.getRegion()) + " (" + entry.getIp() + ")";
                            appendLog("IMAD", "Connected " + activeServerLabel + " in " + handshakeMs + "ms");
                            SwingUtilities.invokeLater(this::updateSelectedServerCard);
                            return Unit.INSTANCE;
                        },
                        count -> {
                            activeTunnels = count;
                            return Unit.INSTANCE;
                        },
                        () -> {
                            failoverCount++;
                            appendLog("POOL", "Failover #" + failoverCount + " triggered");
                            return Unit.INSTANCE;
                        },
                        (sent, recv) -> {
                            totalSent.addAndGet(sent);
                            totalRecv.addAndGet(recv);
                            return Unit.INSTANCE;
                        },
                        (tag, msg, isErr) -> {
                            appendLog(tag, msg);
                            return Unit.INSTANCE;
                        },
                        reason -> {
                            appendLog("IMAD", "Disconnected: " + reason);
                            SystemProxyHelper.restoreProxy();
                            SwingUtilities.invokeLater(() -> {
                                if (status != NasmeComponents.Status.STOPPING && status != NasmeComponents.Status.DISCONNECTED) {
                                    showError(reason);
                                    setStatus(NasmeComponents.Status.ERROR, "Connection failed — tap button to retry");
                                } else {
                                    setStatus(NasmeComponents.Status.DISCONNECTED, "Optimized automatically — just tap Connect");
                                }
                                socksPort = 0;
                                httpPort = 0;
                                connectedSinceMs = 0;
                                httpProxyText.setText("http://127.0.0.1:—");
                                socksProxyText.setText("socks5h://127.0.0.1:—");
                                updateProxyLabel();
                                updateSelectedServerCard();
                            });
                            return Unit.INSTANCE;
                        }
                );
                this.engine = eng;
                eng.start(Collections.emptyList(), reg, pin, pool);
            } catch (Throwable t) {
                SystemProxyHelper.restoreProxy();
                String msg = t.getMessage() != null ? t.getMessage() : "Failed to start NASME engine";
                appendLog("ERROR", msg);
                SwingUtilities.invokeLater(() -> {
                    showError(msg);
                    setStatus(NasmeComponents.Status.ERROR, "Connection failed — tap button to retry");
                });
            }
        });
    }

    private void disconnectTunnel() {
        setStatus(NasmeComponents.Status.STOPPING, "Disconnecting...");
        SystemProxyHelper.restoreProxy();
        final ImadSshTunnelEngine eng = this.engine;
        this.engine = null;
        bgPool.submit(() -> {
            try { if (eng != null) eng.stop(); } catch (Throwable ignored) {}
            SwingUtilities.invokeLater(() -> {
                socksPort = 0;
                httpPort = 0;
                connectedSinceMs = 0;
                activeServerLabel = "";
                activeServerRegion = "";
                httpProxyText.setText("http://127.0.0.1:—");
                socksProxyText.setText("socks5h://127.0.0.1:—");
                downRateLabel.setText("0 B/s");
                upRateLabel.setText("0 B/s");
                setStatus(NasmeComponents.Status.DISCONNECTED, "Optimized automatically — just tap Connect");
                updateProxyLabel();
                updateSelectedServerCard();
            });
        });
    }

    private void setStatus(NasmeComponents.Status s, String subtitle) {
        this.status = s;
        String elapsed = (s == NasmeComponents.Status.CONNECTED && connectedSinceMs > 0)
                ? NasmeComponents.formatDuration(System.currentTimeMillis() - connectedSinceMs) : "";
        orbButton.setStatus(s, elapsed);
        statusSubtitle.setText(subtitle);
        if (trayToggleItem != null) {
            trayToggleItem.setLabel(s == NasmeComponents.Status.CONNECTED || s == NasmeComponents.Status.CONNECTING
                    ? "Disconnect NASME" : "Connect NASME");
        }
    }

    private void showError(String msg) {
        errorBannerLabel.setText(msg == null ? "Unknown error" : msg);
        errorBannerCard.setVisible(true);
    }

    private void onUiTick() {
        if (status == NasmeComponents.Status.CONNECTED && connectedSinceMs > 0) {
            orbButton.setStatus(status, NasmeComponents.formatDuration(System.currentTimeMillis() - connectedSinceMs));
            long now = System.currentTimeMillis();
            double dt = Math.max(0.2, (now - prevSampleMs) / 1000.0);
            long curSent = totalSent.get();
            long curRecv = totalRecv.get();
            long upBps = Math.max(0L, Math.round((curSent - prevSent) / dt));
            long downBps = Math.max(0L, Math.round((curRecv - prevRecv) / dt));
            prevSent = curSent;
            prevRecv = curRecv;
            prevSampleMs = now;
            if (downBps > peakDownBps) peakDownBps = downBps;

            downRateLabel.setText(NasmeComponents.formatRate(downBps));
            upRateLabel.setText(NasmeComponents.formatRate(upBps));
            downTotalLabel.setText("Total " + NasmeComponents.formatBytes(curRecv));
            upTotalLabel.setText("Total " + NasmeComponents.formatBytes(curSent));
            peakRateLabel.setText("Peak ↓ " + NasmeComponents.formatRate(peakDownBps));
            sparkline.addSample(downBps, upBps);
        }
    }

    // ── Best Auto & UI Helpers ──────────────────────────────────────────────────

    private boolean isBestAuto() {
        return selectedRegion.isEmpty() && pinnedIp.isEmpty() && tunnelPoolSize == 2 && autoSystemProxy;
    }

    private void applyBestAuto() {
        selectedRegion = "";
        pinnedIp = "";
        tunnelPoolSize = 2;
        autoSystemProxy = true;
        poolSlider.setValue(2);
        systemProxyCheck.setSelected(true);
        refreshRegionCombo();
        updateBestAutoIndicator();
        updateSelectedServerCard();
        updateProxyLabel();
        appendLog("AUTO", "Restored Best Auto settings.");
    }

    private void updateBestAutoIndicator() {
        boolean best = isBestAuto();
        if (best) {
            bestAutoBadge.update("✓ Best Auto Settings Active", NasmeComponents.Palette.EMERALD,
                    new Color(0x10, 0xE8, 0x9F, 32), new Color(0x10, 0xE8, 0x9F, 110));
            settingsModeBadge.update("ON", NasmeComponents.Palette.EMERALD,
                    new Color(0x10, 0xE8, 0x9F, 32), new Color(0x10, 0xE8, 0x9F, 110));
            resetBestBtn.setEnabled(false);
        } else {
            bestAutoBadge.update("Custom • Tap for Best Auto", NasmeComponents.Palette.AMBER,
                    new Color(0xFF, 0xB7, 0x4D, 32), new Color(0xFF, 0xB7, 0x4D, 110));
            settingsModeBadge.update("CUSTOM", NasmeComponents.Palette.AMBER,
                    new Color(0xFF, 0xB7, 0x4D, 32), new Color(0xFF, 0xB7, 0x4D, 110));
            resetBestBtn.setEnabled(true);
        }
    }

    private void updateSelectedServerCard() {
        if (status == NasmeComponents.Status.CONNECTED && !activeServerLabel.isEmpty()) {
            selectedServerTitle.setText(activeServerLabel);
            selectedServerSub.setText("Connected • " + activeTunnels + "/" + tunnelPoolSize + " tunnels active");
        } else if (!pinnedIp.isEmpty()) {
            selectedServerTitle.setText(ImadRegions.INSTANCE.regionName(selectedRegion) + " (Pinned)");
            selectedServerSub.setText(pinnedIp + " • Tap to change server");
        } else if (!selectedRegion.isEmpty()) {
            selectedServerTitle.setText(ImadRegions.INSTANCE.regionName(selectedRegion));
            selectedServerSub.setText("Auto-picks fastest server in " + selectedRegion);
        } else {
            selectedServerTitle.setText("Fastest Auto");
            selectedServerSub.setText("Automatically picks the fastest nearby server");
        }
    }

    private void updateProxyLabel() {
        if (status == NasmeComponents.Status.CONNECTED && SystemProxyHelper.isApplied()) {
            proxyStatusLabel.setText("<html><b style='color:#10E89F'>● System Proxy ON</b><br>127.0.0.1:" + httpPort + "</html>");
        } else if (status == NasmeComponents.Status.CONNECTED) {
            proxyStatusLabel.setText("<html><b style='color:#00E5FF'>● Proxy Ready</b><br>127.0.0.1:" + httpPort + "</html>");
        } else if (autoSystemProxy) {
            proxyStatusLabel.setText("<html><b>System Proxy</b><br>Auto on Connect</html>");
        } else {
            proxyStatusLabel.setText("<html><b>System Proxy</b><br>Manual mode</html>");
        }
    }

    private void refreshRegionCombo() {
        Set<String> codes = new TreeSet<>();
        for (ImadServerEntry e : allServers) codes.add(e.getRegion());
        DefaultComboBoxModel<String> model = new DefaultComboBoxModel<>();
        model.addElement("AUTO - Fastest Nearby");
        for (String c : codes) {
            model.addElement(c + " - " + ImadRegions.INSTANCE.regionName(c));
        }
        regionCombo.setModel(model);
        regionCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean isSelected, boolean cellHasFocus) {
                Component comp = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                comp.setBackground(isSelected ? new Color(0x00, 0xE5, 0xFF, 55) : NasmeComponents.Palette.CARD_HIGH);
                comp.setForeground(NasmeComponents.Palette.TEXT);
                return comp;
            }
        });
        if (selectedRegion.isEmpty()) {
            regionCombo.setSelectedIndex(0);
        } else {
            for (int i = 0; i < model.getSize(); i++) {
                if (model.getElementAt(i).startsWith(selectedRegion + " - ")) {
                    regionCombo.setSelectedIndex(i);
                    break;
                }
            }
        }
    }

    private void refreshServerTable() {
        String q = searchField.getText().trim().toLowerCase(Locale.ROOT);
        List<ServerRow> copy;
        synchronized (serverRows) {
            copy = new ArrayList<>(serverRows);
        }
        copy.sort(Comparator
                .comparing((ServerRow r) -> !r.online)
                .thenComparingInt(r -> r.latencyMs > 0 ? r.latencyMs : 99999));

        serverTableModel.setRowCount(0);
        int onlineCount = 0;
        for (ServerRow sr : copy) {
            if (sr.online) onlineCount++;
            String regName = ImadRegions.INSTANCE.regionName(sr.entry.getRegion());
            if (!q.isEmpty() && !regName.toLowerCase(Locale.ROOT).contains(q)
                    && !sr.entry.getRegion().toLowerCase(Locale.ROOT).contains(q)
                    && !sr.entry.getIp().contains(q)) {
                continue;
            }
            String latText = sr.online ? (sr.latencyMs > 0 ? sr.latencyMs + "ms" : "OK") : "OFF";
            serverTableModel.addRow(new Object[]{regName + " (" + sr.entry.getRegion() + ")", sr.entry.getIp(), latText});
        }
        liveServersBadge.setText(onlineCount + " LIVE");
    }

    private void runServerProbe() {
        probeBtn.setEnabled(false);
        probeBtn.setText("Probing...");
        probeStatusLabel.setText("Measuring TCP latency across " + serverRows.size() + " servers...");
        AtomicInteger done = new AtomicInteger(0);
        AtomicInteger alive = new AtomicInteger(0);
        int total = serverRows.size();

        bgPool.submit(() -> {
            ExecutorService probers = Executors.newFixedThreadPool(20);
            for (ServerRow sr : serverRows) {
                probers.submit(() -> {
                    long t0 = System.nanoTime();
                    boolean ok = false;
                    int ms = -1;
                    try (Socket s = new Socket()) {
                        s.connect(new InetSocketAddress(sr.entry.getIp(), sr.entry.getSshPort()), 1200);
                        ms = (int) Math.max(1L, (System.nanoTime() - t0) / 1_000_000L);
                        ok = true;
                        alive.incrementAndGet();
                    } catch (Throwable ignored) {}
                    sr.online = ok;
                    sr.latencyMs = ms;
                    int d = done.incrementAndGet();
                    if (d % 20 == 0 || d == total) {
                        SwingUtilities.invokeLater(() -> {
                            probeStatusLabel.setText("Scanned " + d + "/" + total + " • " + alive.get() + " online");
                            if (d == total) refreshServerTable();
                        });
                    }
                });
            }
            probers.shutdown();
            try { probers.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            SwingUtilities.invokeLater(() -> {
                probeBtn.setEnabled(true);
                probeBtn.setText("Probe All");
                probeStatusLabel.setText("Done — " + alive.get() + "/" + total + " online. Tap any server to pin.");
                refreshServerTable();
            });
        });
    }

    private void runSpeedTest() {
        startSpeedBtn.setEnabled(false);
        startSpeedBtn.setText("Testing...");
        final int proxyPort = (status == NasmeComponents.Status.CONNECTED) ? httpPort : 0;
        stExitLabel.setText(proxyPort > 0 ? "Testing through NASME VPN..." : "Testing direct internet (VPN off)...");

        bgPool.submit(() -> {
            NasmeSpeedTester.Result r = NasmeSpeedTester.run(proxyPort, (phase, progress, liveMbps, ping, jit, dl, ul, ip, colo) ->
                    SwingUtilities.invokeLater(() -> {
                        speedGauge.update(phase, progress, liveMbps);
                        if (ping > 0) stPingVal.setText(String.format(Locale.US, "%.1f ms", ping));
                        if (jit > 0) stJitterVal.setText(String.format(Locale.US, "%.1f ms", jit));
                        if (dl > 0) stDlVal.setText(NasmeSpeedTester.formatMbps(dl) + " Mbps");
                        if (ul > 0) stUlVal.setText(NasmeSpeedTester.formatMbps(ul) + " Mbps");
                        if (!ip.isEmpty()) stExitLabel.setText((proxyPort > 0 ? "VPN Exit: " : "Direct IP: ") + ip + (colo.isEmpty() ? "" : " (" + colo + ")"));
                    }));

            SwingUtilities.invokeLater(() -> {
                startSpeedBtn.setEnabled(true);
                startSpeedBtn.setText("Start Speed Test");
                if (r.error != null && !r.error.isEmpty()) {
                    stExitLabel.setText("Error: " + r.error);
                } else {
                    String line = String.format(Locale.US, "[%s] %s | %.1fms (jit %.1f) | ↓ %s | ↑ %s Mbps",
                            timeFmt.format(new Date()),
                            r.viaVpn ? "VPN" : "DIRECT",
                            r.pingMs, r.jitterMs,
                            NasmeSpeedTester.formatMbps(r.downloadMbps),
                            NasmeSpeedTester.formatMbps(r.uploadMbps));
                    if (stHistoryArea.getText().startsWith("No tests")) stHistoryArea.setText(line);
                    else stHistoryArea.setText(line + "\n" + stHistoryArea.getText());
                }
            });
        });
    }

    private void copyToClipboard(String text) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
            appendLog("COPY", "Copied " + text);
        } catch (Throwable ignored) {}
    }

    private void appendLog(String tag, String msg) {
        String line = "[" + timeFmt.format(new Date()) + "] " + tag + ": " + msg;
        SwingUtilities.invokeLater(() -> {
            logArea.append(line + "\n");
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    private void setupTray(Image iconImg) {
        try {
            if (!SystemTray.isSupported()) return;
            SystemTray tray = SystemTray.getSystemTray();
            PopupMenu menu = new PopupMenu();
            MenuItem showItem = new MenuItem("Open NASME");
            showItem.addActionListener(e -> { setVisible(true); setState(NORMAL); toFront(); });
            trayToggleItem = new MenuItem("Connect NASME");
            trayToggleItem.addActionListener(e -> SwingUtilities.invokeLater(this::toggleConnect));
            MenuItem quitItem = new MenuItem("Quit NASME");
            quitItem.addActionListener(e -> shutdownAndExit());
            menu.add(showItem);
            menu.add(trayToggleItem);
            menu.addSeparator();
            menu.add(quitItem);

            trayIcon = new TrayIcon(iconImg.getScaledInstance(16, 16, Image.SCALE_SMOOTH), "NASME VPN", menu);
            trayIcon.setImageAutoSize(true);
            trayIcon.addActionListener(e -> { setVisible(true); setState(NORMAL); toFront(); });
            tray.add(trayIcon);
        } catch (Throwable ignored) {
            // Tray optional on minimal desktop environments
        }
    }

    private void shutdownAndExit() {
        uiTickTimer.stop();
        orbButton.stopAnimation();
        SystemProxyHelper.restoreProxy();
        ImadSshTunnelEngine eng = this.engine;
        this.engine = null;
        if (eng != null) {
            try { eng.stop(); } catch (Throwable ignored) {}
        }
        if (trayIcon != null) {
            try { SystemTray.getSystemTray().remove(trayIcon); } catch (Throwable ignored) {}
        }
        dispose();
        System.exit(0);
    }
}
