package velox.api.layer1.addons.zones;

import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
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
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;

import velox.gui.StrategyPanel;

/** Builds the settings UI for one instrument and writes every change back to its {@link InstrumentState}. */
final class SettingsPanels {

    private final InstrumentState st;
    private final BooleanSupplier sitConnected;
    private boolean updating;

    private final JComboBox<ZoneSettings.EventSource> sourceCombo = new JComboBox<>(ZoneSettings.EventSource.values());
    private final JSpinner stopMinValue = intSpinner(100, 1, 1000000, 10);
    private final JSpinner iceMinValue = intSpinner(100, 1, 1000000, 10);
    private final JSpinner stopSpikeSec = doubleSpinner(3, 0.1, 3600, 1);
    private final JSpinner iceSpikeSec = doubleSpinner(30, 0.1, 3600, 5);
    private final JCheckBox autoCut = new JCheckBox("Neue Zone cuttet alle vorherigen Zonen automatisch");
    private final JCheckBox extendRight = new JCheckBox("Neue Zonen nach rechts verlängern (bis die nächste Zone sie cuttet)");
    private final JTextField keyBuyIce = keyField();
    private final JTextField keySellIce = keyField();
    private final JTextField keyBuyStop = keyField();
    private final JTextField keySellStop = keyField();

    private final JSpinner mboRunMinLevels = intSpinner(6, 1, 1000, 1);
    private final JSpinner mboRunGapMs = intSpinner(50, 1, 10000, 10);
    private final JSpinner mboIceMinReloads = intSpinner(3, 1, 1000, 1);
    private final JSpinner mboIceReloadMs = intSpinner(300, 1, 10000, 50);
    private final JSpinner mboIceWindowSec = doubleSpinner(5, 0.1, 600, 1);

    private final JCheckBox atrEnabled = new JCheckBox("ATR-Linien anzeigen");
    private final JSpinner atrMinutes = intSpinner(5, 1, 240, 1);
    private final JSpinner atrPeriod = intSpinner(14, 1, 200, 1);
    private final JTextField atrMultipliers = new JTextField("1, 2", 10);
    private final JComboBox<ZoneSettings.LineKind> buyLine = new JComboBox<>(ZoneSettings.LineKind.values());
    private final JComboBox<ZoneSettings.LineKind> sellLine = new JComboBox<>(ZoneSettings.LineKind.values());
    private final JSpinner fontSize = intSpinner(14, 8, 40, 1);
    private final JSpinner zoneLineWidth = intSpinner(1, 1, 8, 1);
    private final JSpinner atrLineWidth = intSpinner(1, 1, 8, 1);
    private final JCheckBox enableStops = new JCheckBox("Stops aktiv");
    private final JCheckBox enableIcebergs = new JCheckBox("Icebergs aktiv");
    private final JCheckBox infoLabel = new JCheckBox("Info-Label anzeigen");

    private final StyleControls stopStyle = new StyleControls("Stop-Zonen (pink)", false);
    private final StyleControls iceStyle = new StyleControls("Iceberg-Zonen (blau)", false);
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

        // ---- source and spikes
        StrategyPanel calc = new StrategyPanel("Spikes (" + st.alias + ")");
        calc.setLayout(new GridBagLayout());
        int row = 0;
        place(calc, new JLabel("Ereignisquelle:"), 0, row, 1);
        place(calc, sourceCombo, 1, row++, 1);
        place(calc, new JLabel("<html><body style='width:300px'>" + (sitConnected.getAsBoolean()
                ? "SI On-Chart: verbunden."
                : "SI On-Chart: NICHT verbunden (Freigabe durch Bookmap nötig). 'Automatisch' nutzt dann die eigene MBO-Erkennung, eine Näherung und nicht das Ergebnis des Sub-Charts.")
                + "<br>" + (st.mboSeen ? "MBO-Daten: werden empfangen." : "MBO-Daten: bisher keine empfangen.")
                + "<br>Die Spike-Einstellungen des Sub-Charts kann das Add-on nicht auslesen: bitte hier dieselben Werte eintragen."
                + "</body></html>"), 0, row++, 2);
        place(calc, enableStops, 0, row++, 2);
        row = addRow(calc, row, "Stops: Mindestwert (Kontrakte):", stopMinValue);
        row = addRow(calc, row, "Stops: Spike-Dauer (s):", stopSpikeSec);
        place(calc, enableIcebergs, 0, row++, 2);
        row = addRow(calc, row, "Icebergs: Mindestwert (Kontrakte):", iceMinValue);
        row = addRow(calc, row, "Icebergs: Spike-Dauer (s):", iceSpikeSec);

        // ---- zone behaviour and keys
        StrategyPanel behaviour = new StrategyPanel("Zonen-Verhalten und Tasten");
        behaviour.setLayout(new GridBagLayout());
        row = 0;
        place(behaviour, autoCut, 0, row++, 2);
        place(behaviour, extendRight, 0, row++, 2);
        place(behaviour, new JLabel("<html><body style='width:300px'>Manuell zeichnen: Taste drücken, dann im Chart klicken, gedrückt halten, ziehen, loslassen. Höhe ändern: T oder B halten und Mausrad.</body></html>"), 0, row++, 2);
        row = addRow(behaviour, row, "Buy Iceberg (blau, durchgezogen):", keyBuyIce);
        row = addRow(behaviour, row, "Sell Iceberg (blau, gestrichelt):", keySellIce);
        row = addRow(behaviour, row, "Buy Stop (pink, durchgezogen):", keyBuyStop);
        row = addRow(behaviour, row, "Sell Stop (pink, gestrichelt):", keySellStop);

        // ---- ATR
        StrategyPanel atrPanel = new StrategyPanel("ATR");
        atrPanel.setLayout(new GridBagLayout());
        row = 0;
        place(atrPanel, atrEnabled, 0, row++, 2);
        row = addRow(atrPanel, row, "Zeitrahmen (Minuten):", atrMinutes);
        row = addRow(atrPanel, row, "Periode:", atrPeriod);
        place(atrPanel, new JLabel("Multiplikatoren (Anzahl = Einträge):"), 0, row, 1);
        place(atrPanel, atrMultipliers, 1, row++, 1);

        // ---- own MBO detection
        StrategyPanel mboPanel = new StrategyPanel("Eigene MBO-Erkennung (Näherung)");
        mboPanel.setLayout(new GridBagLayout());
        row = 0;
        row = addRow(mboPanel, row, "Stop-Run Min-Levels:", mboRunMinLevels);
        row = addRow(mboPanel, row, "Stop-Run Pause (ms):", mboRunGapMs);
        row = addRow(mboPanel, row, "Iceberg Min-Nachladungen:", mboIceMinReloads);
        row = addRow(mboPanel, row, "Iceberg Nachlade-Zeit (ms):", mboIceReloadMs);
        row = addRow(mboPanel, row, "Iceberg Sequenz-Fenster (s):", mboIceWindowSec);

        // ---- look
        StrategyPanel look = new StrategyPanel("Darstellung");
        look.setLayout(new GridBagLayout());
        row = 0;
        place(look, infoLabel, 0, row++, 4);
        row = addRow(look, row, "Schriftgröße:", fontSize);
        row = addRow(look, row, "Rand-Dicke Zonen (px):", zoneLineWidth);
        row = addRow(look, row, "Dicke ATR-Linien (px):", atrLineWidth);
        place(look, new JLabel("Linie Buy:"), 0, row, 1);
        place(look, buyLine, 1, row++, 2);
        place(look, new JLabel("Linie Sell:"), 0, row, 1);
        place(look, sellLine, 1, row++, 2);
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
        for (JSpinner sp : new JSpinner[] {stopMinValue, iceMinValue, stopSpikeSec, iceSpikeSec,
                mboRunMinLevels, mboRunGapMs, mboIceMinReloads, mboIceReloadMs, mboIceWindowSec,
                atrMinutes, atrPeriod, fontSize, zoneLineWidth, atrLineWidth}) {
            sp.addChangeListener(e -> changed());
        }
        for (JTextField tf : new JTextField[] {keyBuyIce, keySellIce, keyBuyStop, keySellStop, atrMultipliers}) {
            tf.addActionListener(e -> changed());
            tf.addFocusListener(new FocusAdapter() {
                @Override
                public void focusLost(FocusEvent e) { changed(); }
            });
        }
        sourceCombo.addActionListener(e -> changed());
        buyLine.addActionListener(e -> changed());
        sellLine.addActionListener(e -> changed());
        for (JCheckBox cb : new JCheckBox[] {enableStops, enableIcebergs, infoLabel, autoCut, extendRight, atrEnabled}) {
            cb.addActionListener(e -> changed());
        }

        return new StrategyPanel[] {calc, behaviour, atrPanel, mboPanel, look, presets};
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
        n.stopMinValue = num(stopMinValue).intValue();
        n.iceMinValue = num(iceMinValue).intValue();
        n.stopSpikeSec = num(stopSpikeSec).doubleValue();
        n.iceSpikeSec = num(iceSpikeSec).doubleValue();
        n.autoCut = autoCut.isSelected();
        n.extendRight = extendRight.isSelected();
        n.keyBuyIceberg = keyOr(keyBuyIce, "F1");
        n.keySellIceberg = keyOr(keySellIce, "F2");
        n.keyBuyStop = keyOr(keyBuyStop, "F3");
        n.keySellStop = keyOr(keySellStop, "F4");
        n.mboRunMinLevels = num(mboRunMinLevels).intValue();
        n.mboRunGapMs = num(mboRunGapMs).intValue();
        n.mboIceMinReloads = num(mboIceMinReloads).intValue();
        n.mboIceReloadMs = num(mboIceReloadMs).intValue();
        n.mboIceWindowSec = num(mboIceWindowSec).doubleValue();
        n.atrEnabled = atrEnabled.isSelected();
        n.atrMinutes = num(atrMinutes).intValue();
        n.atrPeriod = num(atrPeriod).intValue();
        n.atrMultipliers = atrMultipliers.getText().trim().isEmpty() ? "1, 2" : atrMultipliers.getText().trim();
        n.labelFontSize = num(fontSize).intValue();
        n.zoneLineWidth = num(zoneLineWidth).intValue();
        n.atrLineWidth = num(atrLineWidth).intValue();
        n.showInfoLabel = infoLabel.isSelected();
        n.buyLine = (ZoneSettings.LineKind) buyLine.getSelectedItem();
        n.sellLine = (ZoneSettings.LineKind) sellLine.getSelectedItem();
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
        stopMinValue.setValue(Integer.valueOf(s.stopMinValue));
        iceMinValue.setValue(Integer.valueOf(s.iceMinValue));
        stopSpikeSec.setValue(Double.valueOf(s.stopSpikeSec));
        iceSpikeSec.setValue(Double.valueOf(s.iceSpikeSec));
        autoCut.setSelected(s.autoCut);
        extendRight.setSelected(s.extendRight);
        keyBuyIce.setText(s.keyBuyIceberg);
        keySellIce.setText(s.keySellIceberg);
        keyBuyStop.setText(s.keyBuyStop);
        keySellStop.setText(s.keySellStop);
        mboRunMinLevels.setValue(Integer.valueOf(s.mboRunMinLevels));
        mboRunGapMs.setValue(Integer.valueOf(s.mboRunGapMs));
        mboIceMinReloads.setValue(Integer.valueOf(s.mboIceMinReloads));
        mboIceReloadMs.setValue(Integer.valueOf(s.mboIceReloadMs));
        mboIceWindowSec.setValue(Double.valueOf(s.mboIceWindowSec));
        atrEnabled.setSelected(s.atrEnabled);
        atrMinutes.setValue(Integer.valueOf(s.atrMinutes));
        atrPeriod.setValue(Integer.valueOf(s.atrPeriod));
        atrMultipliers.setText(s.atrMultipliers);
        fontSize.setValue(Integer.valueOf(s.labelFontSize));
        zoneLineWidth.setValue(Integer.valueOf(s.zoneLineWidth));
        atrLineWidth.setValue(Integer.valueOf(s.atrLineWidth));
        infoLabel.setSelected(s.showInfoLabel);
        buyLine.setSelectedItem(s.buyLine);
        sellLine.setSelectedItem(s.sellLine);
        stopStyle.write(s.stopZone);
        iceStyle.write(s.icebergZone);
        atrStyle.write(s.atrLine);
        textStyle.write(s.labelText);
    }

    private static String keyOr(JTextField f, String def) {
        String v = f.getText().trim();
        return v.isEmpty() ? def : v;
    }

    private static JTextField keyField() { return new JTextField(6); }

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

    private static int addRow(JPanel p, int row, String label, Component sp) {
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
