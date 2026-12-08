package velox.api.layer1.addons.zones;

import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.image.BufferedImage;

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
import java.util.function.BooleanSupplier;

import velox.gui.StrategyPanel;

/** Builds the settings UI for one instrument and writes every change back to its {@link InstrumentState}. */
final class SettingsPanels {

    private final InstrumentState st;
    private final BooleanSupplier sitConnected;
    private boolean updating;

    private final JComboBox<ZoneSettings.EventSource> sourceCombo = new JComboBox<>(ZoneSettings.EventSource.values());
    private final JCheckBox enableStops = new JCheckBox("Stop-Zonen aktiv");
    private final JCheckBox enableIcebergs = new JCheckBox("Iceberg-Zonen aktiv");
    private final JSpinner stopMinSize = intSpinner(5, 1, 100000, 1);
    private final JSpinner stopThreshold = doubleSpinner(60, 1, 10000000, 5);
    private final JSpinner iceMinSize = intSpinner(1, 1, 100000, 1);
    private final JSpinner iceThreshold = doubleSpinner(10, 1, 10000000, 5);
    private final JSpinner fontSize = intSpinner(14, 8, 40, 1);
    private final JSpinner duration = doubleSpinner(3, 0, 3600, 0.5);
    private final JSpinner halfLife = doubleSpinner(5, 0.1, 3600, 0.5);
    private final JSpinner resetRatio = doubleSpinner(60, 1, 99, 5);
    private final JSpinner atrLines = intSpinner(2, 0, 6, 1);
    private final JSpinner atrPeriod = intSpinner(14, 1, 200, 1);
    private final JSpinner maxZones = intSpinner(40, 1, 500, 5);
    private final JCheckBox infoLabel = new JCheckBox("Info-Label über Zone anzeigen");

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

        // ---- logic
        StrategyPanel logic = new StrategyPanel("Zonen-Logik (" + st.alias + ")");
        logic.setLayout(new GridBagLayout());
        int row = 0;
        place(logic, new JLabel("Ereignisquelle:"), 0, row, 1);
        place(logic, sourceCombo, 1, row, 1);
        row++;
        place(logic, new JLabel(sitConnected.getAsBoolean()
                ? "Verbindung zu 'Stops&Icebergs On-Chart': verbunden"
                : "Verbindung zu 'Stops&Icebergs On-Chart': NICHT verbunden (dieses Add-on aktivieren, dann Fenster neu öffnen)"),
                0, row, 2);
        row++;
        row = addRow(logic, row, "Stops: Min Event Size (Kontrakte):", stopMinSize);
        row = addRow(logic, row, "Stops: Start Volume Threshold:", stopThreshold);
        row = addRow(logic, row, "Icebergs: Min Event Size (Kontrakte):", iceMinSize);
        row = addRow(logic, row, "Icebergs: Start Volume Threshold:", iceThreshold);
        row = addRow(logic, row, "Min Event Duration (Sek.):", duration);
        row = addRow(logic, row, "Decay Half-Life (Sek.):", halfLife);
        row = addRow(logic, row, "Double-Spike Reset Ratio (%):", resetRatio);
        row = addRow(logic, row, "Number of ATR Lines:", atrLines);
        row = addRow(logic, row, "ATR Period (5-Min Kerzen):", atrPeriod);
        row = addRow(logic, row, "Max Zonen im Chart:", maxZones);

        // ---- look
        StrategyPanel look = new StrategyPanel("Darstellung");
        look.setLayout(new GridBagLayout());
        place(look, enableStops, 0, 0, 4);
        place(look, enableIcebergs, 0, 1, 4);
        place(look, infoLabel, 0, 2, 4);
        place(look, new JLabel("Schriftgröße Labels:"), 0, 3, 1);
        place(look, fontSize, 1, 3, 1);
        place(look, new JLabel("Farbe"), 1, 4, 1);
        place(look, new JLabel("Deckkraft %"), 2, 4, 1);
        place(look, new JLabel("Linienart"), 3, 4, 1);
        int r = 5;
        for (StyleControls sc : new StyleControls[] {stopStyle, iceStyle, atrStyle, textStyle}) {
            place(look, new JLabel(sc.title + ":"), 0, r, 1);
            place(look, sc.colorBtn, 1, r, 1);
            place(look, sc.alpha, 2, r, 1);
            if (sc.hasLine) place(look, sc.line, 3, r, 1);
            r++;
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
        for (JSpinner sp : new JSpinner[] {stopMinSize, stopThreshold, iceMinSize, iceThreshold, fontSize, duration, halfLife, resetRatio, atrLines, atrPeriod, maxZones}) {
            sp.addChangeListener(e -> changed());
        }
        sourceCombo.addActionListener(e -> changed());
        enableStops.addActionListener(e -> changed());
        enableIcebergs.addActionListener(e -> changed());
        infoLabel.addActionListener(e -> changed());

        return new StrategyPanel[] {logic, look, presets};
    }

    // ------------------------------------------------------------------ model <-> controls

    private void changed() {
        if (updating) return;
        st.applySettings(read());
    }

    private ZoneSettings read() {
        ZoneSettings n = new ZoneSettings();
        n.eventSource = (ZoneSettings.EventSource) sourceCombo.getSelectedItem();
        n.enableStops = enableStops.isSelected();
        n.enableIcebergs = enableIcebergs.isSelected();
        n.stopMinEventSize = ((Number) stopMinSize.getValue()).intValue();
        n.stopStartVolumeThreshold = ((Number) stopThreshold.getValue()).doubleValue();
        n.iceMinEventSize = ((Number) iceMinSize.getValue()).intValue();
        n.iceStartVolumeThreshold = ((Number) iceThreshold.getValue()).doubleValue();
        n.labelFontSize = ((Number) fontSize.getValue()).intValue();
        n.minEventDurationSec = ((Number) duration.getValue()).doubleValue();
        n.halfLifeSec = ((Number) halfLife.getValue()).doubleValue();
        n.resetRatioPct = ((Number) resetRatio.getValue()).doubleValue();
        n.numAtrLines = ((Number) atrLines.getValue()).intValue();
        n.atrPeriod = ((Number) atrPeriod.getValue()).intValue();
        n.maxZones = ((Number) maxZones.getValue()).intValue();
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
        enableStops.setSelected(s.enableStops);
        enableIcebergs.setSelected(s.enableIcebergs);
        stopMinSize.setValue(Integer.valueOf(s.stopMinEventSize));
        stopThreshold.setValue(Double.valueOf(s.stopStartVolumeThreshold));
        iceMinSize.setValue(Integer.valueOf(s.iceMinEventSize));
        iceThreshold.setValue(Double.valueOf(s.iceStartVolumeThreshold));
        fontSize.setValue(Integer.valueOf(s.labelFontSize));
        duration.setValue(Double.valueOf(s.minEventDurationSec));
        halfLife.setValue(Double.valueOf(s.halfLifeSec));
        resetRatio.setValue(Double.valueOf(s.resetRatioPct));
        atrLines.setValue(Integer.valueOf(s.numAtrLines));
        atrPeriod.setValue(Integer.valueOf(s.atrPeriod));
        maxZones.setValue(Integer.valueOf(s.maxZones));
        infoLabel.setSelected(s.showInfoLabel);
        stopStyle.write(s.stopZone);
        iceStyle.write(s.icebergZone);
        atrStyle.write(s.atrLine);
        textStyle.write(s.labelText);
    }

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
            return new ZoneSettings.Style(rgb, ((Number) alpha.getValue()).intValue(), kind);
        }
    }

    // ------------------------------------------------------------------ layout helpers

    private static JSpinner intSpinner(int v, int min, int max, int step) {
        JSpinner sp = new JSpinner(new SpinnerNumberModel(v, min, max, step));
        sp.setPreferredSize(new java.awt.Dimension(85, 24));
        return sp;
    }

    private static JSpinner doubleSpinner(double v, double min, double max, double step) {
        JSpinner sp = new JSpinner(new SpinnerNumberModel(v, min, max, step));
        sp.setPreferredSize(new java.awt.Dimension(85, 24));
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
