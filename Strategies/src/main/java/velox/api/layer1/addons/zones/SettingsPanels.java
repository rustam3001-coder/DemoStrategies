package velox.api.layer1.addons.zones;

import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.image.BufferedImage;
import java.util.function.BooleanSupplier;

import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JColorChooser;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;

import velox.gui.StrategyPanel;

/** Builds the settings UI for one instrument and writes every change back to its {@link InstrumentState}. */
final class SettingsPanels {

    private final InstrumentState st;
    private final BooleanSupplier sitConnected;
    private boolean updating;

    private final JComboBox<ZoneSettings.EventSource> sourceCombo = new JComboBox<>(ZoneSettings.EventSource.values());
    private final JComboBox<ZoneSettings.Mode> modeCombo = new JComboBox<>(ZoneSettings.Mode.values());
    private final JSpinner clusterTicks = intSpinner(8, 1, 1000, 1);
    private final JSpinner rearmPct = doubleSpinner(50, 1, 99, 5);
    private final JSpinner cooldownSec = doubleSpinner(10, 0, 3600, 1);
    private final JSpinner stopMinSize = intSpinner(5, 1, 100000, 1);
    private final JSpinner iceMinSize = intSpinner(1, 1, 100000, 1);

    private final JSpinner halfLife = doubleSpinner(5, 0.1, 3600, 0.5);
    private final JSpinner stopExpThr = doubleSpinner(60, 1, 10000000, 5);
    private final JSpinner iceExpThr = doubleSpinner(10, 1, 10000000, 5);

    private final JSpinner resetWindow = doubleSpinner(30, 1, 86400, 5);
    private final JSpinner stopResetThr = doubleSpinner(60, 1, 10000000, 5);
    private final JSpinner iceResetThr = doubleSpinner(10, 1, 10000000, 5);

    private final JSpinner mboRunMinSize = intSpinner(25, 1, 100000, 5);
    private final JSpinner mboRunMinLevels = intSpinner(6, 1, 1000, 1);
    private final JSpinner mboRunGapMs = intSpinner(50, 1, 10000, 10);
    private final JSpinner mboIceMinReloads = intSpinner(3, 1, 1000, 1);
    private final JSpinner mboIceReloadMs = intSpinner(300, 1, 10000, 50);
    private final JSpinner mboIceWindowSec = doubleSpinner(5, 0.1, 600, 1);

    private final JSpinner atrLines = intSpinner(2, 0, 6, 1);
    private final JSpinner atrPeriod = intSpinner(14, 1, 200, 1);
    private final JSpinner maxZones = intSpinner(40, 1, 500, 5);
    private final JSpinner fontSize = intSpinner(14, 8, 40, 1);
    private final JCheckBox enableStops = new JCheckBox("Stop-Zonen aktiv");
    private final JCheckBox enableIcebergs = new JCheckBox("Iceberg-Zonen aktiv");
    private final JCheckBox infoLabel = new JCheckBox("Info-Label anzeigen");

    private final StyleControls stopStyle = new StyleControls("Stop-Zonen", true);
    private final StyleControls iceStyle = new StyleControls("Iceberg-Zonen", true);
    private final StyleControls atrStyle = new StyleControls("ATR-Linien", true);
    private final StyleControls textStyle = new StyleControls("Label-Text", false);

    private final JComboBox<String> presetCombo = new JComboBox<>();

    SettingsPanels(InstrumentState st, BooleanSupplier sitConnected) {
        this.st = st;
        this.sitConnected = sitConnected;
    }

    StrategyPanel[] build() {
        updating = true;
        write(st.settings);
        refreshPresets(null);
        updating = false;

        // ---- calculation
        StrategyPanel calc = new StrategyPanel("Berechnung (" + st.alias + ")");
        calc.setLayout(new GridBagLayout());
        int row = 0;
        place(calc, new JLabel("Ereignisquelle:"), 0, row, 1);
        place(calc, sourceCombo, 1, row++, 1);
        place(calc, new JLabel("<html><body style='width:260px'>" + (sitConnected.getAsBoolean()
                ? "SIT On-Chart: verbunden"
                : "SIT On-Chart: NICHT verbunden. Im Modus 'Automatisch' läuft dann die eigene MBO-Erkennung, sonst die Trade-Heuristik.")
                + "<br>" + (st.mboSeen ? "MBO-Daten: werden empfangen." : "MBO-Daten: bisher keine empfangen.")
                + "</body></html>"), 0, row++, 2);
        place(calc, new JLabel("Modus:"), 0, row, 1);
        place(calc, modeCombo, 1, row++, 1);
        row = addRow(calc, row, "Cluster (Ticks):", clusterTicks);
        row = addRow(calc, row, "Wieder scharf (%):", rearmPct);
        row = addRow(calc, row, "Cooldown (s):", cooldownSec);
        row = addRow(calc, row, "Stops Min-Größe:", stopMinSize);
        row = addRow(calc, row, "Icebergs Min-Größe:", iceMinSize);

        // ---- exponential
        StrategyPanel expo = new StrategyPanel("EXPONENTIAL");
        expo.setLayout(new GridBagLayout());
        row = 0;
        row = addRow(expo, row, "Halbwertszeit (s):", halfLife);
        row = addRow(expo, row, "Stops Schwelle:", stopExpThr);
        row = addRow(expo, row, "Icebergs Schwelle:", iceExpThr);

        // ---- reset
        StrategyPanel reset = new StrategyPanel("RESET");
        reset.setLayout(new GridBagLayout());
        row = 0;
        row = addRow(reset, row, "Zeitfenster (s):", resetWindow);
        row = addRow(reset, row, "Stops Schwelle:", stopResetThr);
        row = addRow(reset, row, "Icebergs Schwelle:", iceResetThr);

        // ---- own MBO detection
        StrategyPanel mboPanel = new StrategyPanel("Eigene MBO-Erkennung");
        mboPanel.setLayout(new GridBagLayout());
        row = 0;
        row = addRow(mboPanel, row, "Stop-Run Min-Größe:", mboRunMinSize);
        row = addRow(mboPanel, row, "Stop-Run Min-Levels:", mboRunMinLevels);
        row = addRow(mboPanel, row, "Stop-Run Pause (ms):", mboRunGapMs);
        row = addRow(mboPanel, row, "Iceberg Min-Nachladungen:", mboIceMinReloads);
        row = addRow(mboPanel, row, "Iceberg Nachlade-Zeit (ms):", mboIceReloadMs);
        row = addRow(mboPanel, row, "Iceberg Sequenz-Fenster (s):", mboIceWindowSec);

        // ---- look
        StrategyPanel look = new StrategyPanel("Darstellung");
        look.setLayout(new GridBagLayout());
        row = 0;
        place(look, enableStops, 0, row++, 4);
        place(look, enableIcebergs, 0, row++, 4);
        place(look, infoLabel, 0, row++, 4);
        row = addRow(look, row, "ATR-Linien:", atrLines);
        row = addRow(look, row, "ATR-Periode:", atrPeriod);
        row = addRow(look, row, "Max Zonen:", maxZones);
        row = addRow(look, row, "Schriftgröße:", fontSize);
        place(look, new JLabel("Farbe"), 1, row, 1);
        place(look, new JLabel("Deckkr. %"), 2, row, 1);
        place(look, new JLabel("Linie"), 3, row++, 1);
        for (StyleControls sc : new StyleControls[] {stopStyle, iceStyle, atrStyle, textStyle}) {
            place(look, new JLabel(sc.title + ":"), 0, row, 1);
            place(look, sc.colorBtn, 1, row, 1);
            place(look, sc.alpha, 2, row, 1);
            if (sc.hasLine) place(look, sc.line, 3, row, 1);
            row++;
        }

        // ---- presets
        StrategyPanel presets = new StrategyPanel("Presets");
        presets.setLayout(new GridBagLayout());
        place(presets, presetCombo, 0, 0, 3);
        JButton loadBtn = new JButton("Laden");
        JButton saveBtn = new JButton("Speichern als…");
        JButton delBtn = new JButton("Löschen");
        place(presets, loadBtn, 0, 1, 1);
        place(presets, saveBtn, 1, 1, 1);
        place(presets, delBtn, 2, 1, 1);

        loadBtn.addActionListener(e -> {
            String name = (String) presetCombo.getSelectedItem();
            ZoneSettings s = name == null ? null : PresetStore.load(name);
            if (s == null) {
                JOptionPane.showMessageDialog(presets, "Preset konnte nicht geladen werden.");
                return;
            }
            updating = true;
            write(s);
            updating = false;
            changed();
        });
        saveBtn.addActionListener(e -> {
            Object in = JOptionPane.showInputDialog(presets, "Name des Presets:", "Mein Preset");
            if (in == null) return;
            String name = PresetStore.sanitize(in.toString());
            if (name.isEmpty()) return;
            if (PresetStore.isBuiltin(name)) {
                JOptionPane.showMessageDialog(presets, "Dieser Name ist für ein Standard-Preset reserviert.");
                return;
            }
            if (!PresetStore.save(name, read())) {
                JOptionPane.showMessageDialog(presets, "Preset konnte nicht gespeichert werden.");
                return;
            }
            refreshPresets(name);
        });
        delBtn.addActionListener(e -> {
            String name = (String) presetCombo.getSelectedItem();
            if (name == null) return;
            if (PresetStore.isBuiltin(name)) {
                JOptionPane.showMessageDialog(presets, "Standard-Presets können nicht gelöscht werden.");
                return;
            }
            PresetStore.delete(name);
            refreshPresets(null);
        });

        // ---- change listeners
        for (JSpinner sp : new JSpinner[] {clusterTicks, rearmPct, cooldownSec, stopMinSize, iceMinSize, halfLife,
                stopExpThr, iceExpThr, resetWindow, stopResetThr, iceResetThr,
                mboRunMinSize, mboRunMinLevels, mboRunGapMs, mboIceMinReloads, mboIceReloadMs, mboIceWindowSec, atrLines, atrPeriod, maxZones, fontSize}) {
            sp.addChangeListener(e -> changed());
        }
        sourceCombo.addActionListener(e -> changed());
        modeCombo.addActionListener(e -> changed());
        enableStops.addActionListener(e -> changed());
        enableIcebergs.addActionListener(e -> changed());
        infoLabel.addActionListener(e -> changed());

        updateEnabled();
        return new StrategyPanel[] {calc, expo, reset, mboPanel, look, presets};
    }

    // ------------------------------------------------------------------ model <-> controls

    private void changed() {
        updateEnabled();
        if (updating) return;
        st.applySettings(read());
    }

    /** Only the controls of the selected mode can be edited. */
    private void updateEnabled() {
        boolean expo = modeCombo.getSelectedItem() == ZoneSettings.Mode.EXPONENTIAL;
        halfLife.setEnabled(expo);
        stopExpThr.setEnabled(expo);
        iceExpThr.setEnabled(expo);
        resetWindow.setEnabled(!expo);
        stopResetThr.setEnabled(!expo);
        iceResetThr.setEnabled(!expo);
    }

    private ZoneSettings read() {
        ZoneSettings n = new ZoneSettings();
        n.eventSource = (ZoneSettings.EventSource) sourceCombo.getSelectedItem();
        n.mode = (ZoneSettings.Mode) modeCombo.getSelectedItem();
        n.enableStops = enableStops.isSelected();
        n.enableIcebergs = enableIcebergs.isSelected();
        n.clusterTicks = num(clusterTicks).intValue();
        n.rearmPct = num(rearmPct).doubleValue();
        n.cooldownSec = num(cooldownSec).doubleValue();
        n.stopMinEventSize = num(stopMinSize).intValue();
        n.iceMinEventSize = num(iceMinSize).intValue();
        n.halfLifeSec = num(halfLife).doubleValue();
        n.stopExpThreshold = num(stopExpThr).doubleValue();
        n.iceExpThreshold = num(iceExpThr).doubleValue();
        n.resetWindowSec = num(resetWindow).doubleValue();
        n.stopResetThreshold = num(stopResetThr).doubleValue();
        n.iceResetThreshold = num(iceResetThr).doubleValue();
        n.mboRunMinSize = num(mboRunMinSize).intValue();
        n.mboRunMinLevels = num(mboRunMinLevels).intValue();
        n.mboRunGapMs = num(mboRunGapMs).intValue();
        n.mboIceMinReloads = num(mboIceMinReloads).intValue();
        n.mboIceReloadMs = num(mboIceReloadMs).intValue();
        n.mboIceWindowSec = num(mboIceWindowSec).doubleValue();
        n.numAtrLines = num(atrLines).intValue();
        n.atrPeriod = num(atrPeriod).intValue();
        n.maxZones = num(maxZones).intValue();
        n.labelFontSize = num(fontSize).intValue();
        n.showInfoLabel = infoLabel.isSelected();
        n.stopZone = stopStyle.read();
        n.icebergZone = iceStyle.read();
        n.atrLine = atrStyle.read();
        n.labelText = textStyle.read();
        return n;
    }

    /** Callers must set {@code updating = true} around this call. */
    private void write(ZoneSettings s) {
        sourceCombo.setSelectedItem(s.eventSource);
        modeCombo.setSelectedItem(s.mode);
        enableStops.setSelected(s.enableStops);
        enableIcebergs.setSelected(s.enableIcebergs);
        clusterTicks.setValue(Integer.valueOf(s.clusterTicks));
        rearmPct.setValue(Double.valueOf(s.rearmPct));
        cooldownSec.setValue(Double.valueOf(s.cooldownSec));
        stopMinSize.setValue(Integer.valueOf(s.stopMinEventSize));
        iceMinSize.setValue(Integer.valueOf(s.iceMinEventSize));
        halfLife.setValue(Double.valueOf(s.halfLifeSec));
        stopExpThr.setValue(Double.valueOf(s.stopExpThreshold));
        iceExpThr.setValue(Double.valueOf(s.iceExpThreshold));
        resetWindow.setValue(Double.valueOf(s.resetWindowSec));
        stopResetThr.setValue(Double.valueOf(s.stopResetThreshold));
        iceResetThr.setValue(Double.valueOf(s.iceResetThreshold));
        mboRunMinSize.setValue(Integer.valueOf(s.mboRunMinSize));
        mboRunMinLevels.setValue(Integer.valueOf(s.mboRunMinLevels));
        mboRunGapMs.setValue(Integer.valueOf(s.mboRunGapMs));
        mboIceMinReloads.setValue(Integer.valueOf(s.mboIceMinReloads));
        mboIceReloadMs.setValue(Integer.valueOf(s.mboIceReloadMs));
        mboIceWindowSec.setValue(Double.valueOf(s.mboIceWindowSec));
        atrLines.setValue(Integer.valueOf(s.numAtrLines));
        atrPeriod.setValue(Integer.valueOf(s.atrPeriod));
        maxZones.setValue(Integer.valueOf(s.maxZones));
        fontSize.setValue(Integer.valueOf(s.labelFontSize));
        infoLabel.setSelected(s.showInfoLabel);
        stopStyle.write(s.stopZone);
        iceStyle.write(s.icebergZone);
        atrStyle.write(s.atrLine);
        textStyle.write(s.labelText);
    }

    private static Number num(JSpinner sp) { return (Number) sp.getValue(); }

    private void refreshPresets(String select) {
        presetCombo.removeAllItems();
        for (String n : PresetStore.names()) presetCombo.addItem(n);
        if (select != null) presetCombo.setSelectedItem(select);
    }

    // ------------------------------------------------------------------ style row

    private final class StyleControls {
        final String title;
        final boolean hasLine;
        int rgb = 0xFFFFFF;
        final JButton colorBtn = new JButton();
        final JSpinner alpha = intSpinner(50, 0, 100, 5);
        final JComboBox<ZoneSettings.LineKind> line = new JComboBox<>(ZoneSettings.LineKind.values());

        StyleControls(String title, boolean hasLine) {
            this.title = title;
            this.hasLine = hasLine;
            updateSwatch();
            colorBtn.addActionListener(e -> {
                Color c = JColorChooser.showDialog(colorBtn, title, new Color(rgb));
                if (c != null) {
                    rgb = c.getRGB() & 0xFFFFFF;
                    updateSwatch();
                    changed();
                }
            });
            alpha.addChangeListener(e -> changed());
            line.addActionListener(e -> changed());
        }

        private void updateSwatch() {
            BufferedImage bi = new BufferedImage(36, 14, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = bi.createGraphics();
            g.setColor(new Color(rgb));
            g.fillRect(0, 0, 36, 14);
            g.setColor(Color.GRAY);
            g.drawRect(0, 0, 35, 13);
            g.dispose();
            colorBtn.setIcon(new ImageIcon(bi));
        }

        void write(ZoneSettings.Style s) {
            rgb = s.rgb;
            updateSwatch();
            alpha.setValue(Integer.valueOf(s.alphaPct));
            line.setSelectedItem(s.line);
        }

        ZoneSettings.Style read() {
            ZoneSettings.LineKind kind = hasLine ? (ZoneSettings.LineKind) line.getSelectedItem() : ZoneSettings.LineKind.SOLID;
            return new ZoneSettings.Style(rgb, num(alpha).intValue(), kind);
        }
    }

    // ------------------------------------------------------------------ layout helpers

    private static JSpinner intSpinner(int v, int min, int max, int step) {
        JSpinner sp = new JSpinner(new SpinnerNumberModel(v, min, max, step));
        sp.setPreferredSize(new java.awt.Dimension(72, 24));
        return sp;
    }

    private static JSpinner doubleSpinner(double v, double min, double max, double step) {
        JSpinner sp = new JSpinner(new SpinnerNumberModel(v, min, max, step));
        sp.setPreferredSize(new java.awt.Dimension(72, 24));
        return sp;
    }

    private static int addRow(JPanel p, int row, String label, JSpinner sp) {
        place(p, new JLabel(label), 0, row, 1);
        place(p, sp, 1, row, 1);
        return row + 1;
    }

    private static void place(JPanel p, Component c, int x, int y, int width) {
        GridBagConstraints gc = new GridBagConstraints();
        gc.gridx = x;
        gc.gridy = y;
        gc.gridwidth = width;
        gc.anchor = GridBagConstraints.WEST;
        gc.insets = new Insets(3, 4, 3, 6);
        p.add(c, gc);
    }
}
