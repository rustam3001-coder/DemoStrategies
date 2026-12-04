package velox.api.layer1.addons.zones;

import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

import velox.api.layer1.Layer1ApiAdminAdapter;
import velox.api.layer1.Layer1ApiDataAdapter;
import velox.api.layer1.Layer1ApiFinishable;
import velox.api.layer1.Layer1ApiInstrumentAdapter;
import velox.api.layer1.Layer1ApiProvider;
import velox.api.layer1.Layer1CustomPanelsGetter;
import velox.api.layer1.annotations.Layer1ApiVersion;
import velox.api.layer1.annotations.Layer1ApiVersionValue;
import velox.api.layer1.annotations.Layer1Attachable;
import velox.api.layer1.annotations.Layer1StrategyName;
import velox.api.layer1.common.ListenableHelper;
import velox.api.layer1.data.InstrumentInfo;
import velox.api.layer1.data.TradeInfo;
import velox.api.layer1.layers.strategies.interfaces.CanvasMouseEvent;
import velox.api.layer1.layers.strategies.interfaces.CanvasMouseEvent.CoordinateRequestType;
import velox.api.layer1.layers.strategies.interfaces.CanvasMouseListener;
import velox.api.layer1.layers.strategies.interfaces.MouseModuleScore;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.CanvasIcon;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.CompositeHorizontalCoordinate;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.CompositeVerticalCoordinate;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.HorizontalCoordinate;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.PreparedImage;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.RelativeDataHorizontalCoordinate;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.RelativeDataVerticalCoordinate;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.RelativePixelHorizontalCoordinate;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.RelativePixelVerticalCoordinate;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvas.VerticalCoordinate;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvasFactory;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpaceCanvasFactory.ScreenSpaceCanvasType;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpacePainter;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpacePainterAdapter;
import velox.api.layer1.layers.strategies.interfaces.ScreenSpacePainterFactory;
import velox.api.layer1.messages.UserMessageLayersChainCreatedTargeted;
import velox.api.layer1.messages.indicators.Layer1ApiUserMessageModifyScreenSpacePainter;
import velox.api.layer1.messages.indicators.IndicatorColorInterface;
import velox.api.layer1.messages.indicators.IndicatorColorScheme;
import velox.api.layer1.messages.indicators.IndicatorLineStyle;
import velox.api.layer1.messages.indicators.IndicatorColorScheme;
import velox.api.layer1.messages.indicators.IndicatorLineStyle;
import velox.api.layer1.messages.indicators.IndicatorColorScheme;
import velox.api.layer1.messages.indicators.IndicatorLineStyle;
import velox.api.layer1.messages.indicators.Layer1ApiUserMessageModifyIndicator;

import velox.gui.StrategyPanel;

/**
 * Draws MBO/trade-derived stop & iceberg zones with frozen ATR levels on the main chart.
 * All geometry is stored as (nanosecond time, price level) and mapped through Bookmap's DATA coordinates.
 */
@Layer1Attachable
@Layer1StrategyName("Stop/Iceberg Zones")
@Layer1ApiVersion(Layer1ApiVersionValue.VERSION2)
public class ZonesAddon implements
        Layer1ApiAdminAdapter,
        Layer1ApiDataAdapter,
        Layer1ApiInstrumentAdapter,
        Layer1ApiFinishable,
        Layer1CustomPanelsGetter,
        ScreenSpacePainterFactory {

    private static final String USER_NAME = "Stop/Iceberg Zones";

    /** Static on purpose: zones survive disable/enable and chart re-creation inside the same Bookmap session. */
    private static final Map<String, InstrumentState> STATES = new ConcurrentHashMap<>();

    private final Layer1ApiProvider provider;
    private volatile boolean painterRegistered;

    public ZonesAddon(Layer1ApiProvider provider) {
        this.provider = provider;
        ListenableHelper.addListeners(provider, this);
    }

    private static InstrumentState state(String alias) {
        String key = (alias == null || alias.isEmpty()) ? "DEFAULT" : alias;
        return STATES.computeIfAbsent(key, InstrumentState::new);
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onUserMessage(Object data) {
        if (data instanceof UserMessageLayersChainCreatedTargeted) {
            UserMessageLayersChainCreatedTargeted m = (UserMessageLayersChainCreatedTargeted) data;
            if (m.targetClass == getClass() && !painterRegistered) {
                painterRegistered = true;
                IndicatorColorScheme colorScheme = new IndicatorColorScheme() {
                    @Override
                    public ColorDescription[] getColors() {
                        return new ColorDescription[] {
                            new ColorDescription(ZonesAddon.class, "Zone Color", new Color(70, 140, 255), false)
                        };
                    }

                    @Override
                    public String getColorFor(Double price) {
                        return "Zone Color";
                    }

                    @Override
                    public ColorIntervalResponse getColorIntervalsList(double valueFrom, double valueTo) {
                        return new ColorIntervalResponse(new String[] {"Zone Color"}, new double[] {});
                    }
                };
                provider.sendUserMessage(Layer1ApiUserMessageModifyIndicator
                        .builder(ZonesAddon.class, USER_NAME)
                        .setIsAdd(true)
                        .setIndicatorColorScheme(colorScheme)
                        .setIndicatorLineStyle(IndicatorLineStyle.NONE)
                        .build());
                provider.sendUserMessage(Layer1ApiUserMessageModifyScreenSpacePainter
                        .builder(ZonesAddon.class, USER_NAME)
                        .setIsAdd(true)
                        .setScreenSpacePainterFactory(this)
                        .build());
            }
        }
    }

    @Override
    public void finish() {
        if (painterRegistered) {
            painterRegistered = false;
            provider.sendUserMessage(Layer1ApiUserMessageModifyScreenSpacePainter
                    .builder(ZonesAddon.class, USER_NAME).setIsAdd(false).build());
            provider.sendUserMessage(Layer1ApiUserMessageModifyIndicator
                    .builder(ZonesAddon.class, USER_NAME)
                    .setIsAdd(false)
                    .build());
        }
    }

    @Override
    public void onInstrumentAdded(String alias, InstrumentInfo info) {
        InstrumentState st = state(alias);
        st.pips = info.pips;    // tick size in price units (e.g. 0.25 for NQ/ES)
    }

import velox.gui.StrategyPanel;

/**
 * Draws MBO/trade-derived stop & iceberg zones with frozen ATR levels on the main chart.
 * All geometry is stored as (nanosecond time, price level) and mapped through Bookmap's DATA coordinates.
 */
@Layer1Attachable
@Layer1StrategyName("Stop/Iceberg Zones")
@Layer1ApiVersion(Layer1ApiVersionValue.VERSION2)
public class ZonesAddon implements
        Layer1ApiAdminAdapter,
        Layer1ApiDataAdapter,
        Layer1ApiInstrumentAdapter,
        Layer1ApiFinishable,
        Layer1CustomPanelsGetter,
        ScreenSpacePainterFactory {

    private static final String USER_NAME = "Stop/Iceberg Zones";

    /** Static on purpose: zones survive disable/enable and chart re-creation inside the same Bookmap session. */
    private static final Map<String, InstrumentState> STATES = new ConcurrentHashMap<>();

    private final Layer1ApiProvider provider;
    private volatile boolean painterRegistered;

    public ZonesAddon(Layer1ApiProvider provider) {
        this.provider = provider;
        ListenableHelper.addListeners(provider, this);
    }

    private static InstrumentState state(String alias) {
        String key = (alias == null || alias.isEmpty()) ? "DEFAULT" : alias;
        return STATES.computeIfAbsent(key, InstrumentState::new);
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onUserMessage(Object data) {
        if (data instanceof UserMessageLayersChainCreatedTargeted) {
            UserMessageLayersChainCreatedTargeted m = (UserMessageLayersChainCreatedTargeted) data;
            if (m.targetClass == getClass() && !painterRegistered) {
                painterRegistered = true;
                IndicatorColorScheme colorScheme = new IndicatorColorScheme() {
                    @Override
                    public ColorDescription[] getColors() {
                        return new ColorDescription[] {
                            new ColorDescription(ZonesAddon.class, "Zone Color", new Color(70, 140, 255), false)
                        };
                    }

                    @Override
                    public String getColorFor(Double price) {
                        return "Zone Color";
                    }

                    @Override
                    public ColorIntervalResponse getColorIntervalsList(double valueFrom, double valueTo) {
                        return new ColorIntervalResponse(new String[] {"Zone Color"}, new double[] {});
                    }
                };
                provider.sendUserMessage(Layer1ApiUserMessageModifyIndicator
                        .builder(ZonesAddon.class, USER_NAME)
                        .setIsAdd(true)
                        .setIndicatorColorScheme(colorScheme)
                        .setIndicatorLineStyle(IndicatorLineStyle.NONE)
                        .build());
                provider.sendUserMessage(Layer1ApiUserMessageModifyScreenSpacePainter
                        .builder(ZonesAddon.class, USER_NAME)
                        .setIsAdd(true)
                        .setScreenSpacePainterFactory(this)
                        .build());
            }
        }
    }

    @Override
    public void finish() {
        if (painterRegistered) {
            painterRegistered = false;
            provider.sendUserMessage(Layer1ApiUserMessageModifyScreenSpacePainter
                    .builder(ZonesAddon.class, USER_NAME).setIsAdd(false).build());
            provider.sendUserMessage(Layer1ApiUserMessageModifyIndicator
                    .builder(ZonesAddon.class, USER_NAME)
                    .setIsAdd(false)
                    .build());
        }
    }

    @Override
    public void onInstrumentAdded(String alias, InstrumentInfo info) {
        InstrumentState st = state(alias);
        st.pips = info.pips;    // tick size in price units (e.g. 0.r NQ/ES)
    }



 @Override
 public void onInstrumentRemoved(String alias) {
     // keep the state on purpose (zones are retained across instrument/chart switches)
 }

 // ---------------------------------------------------------------- data thread

 @Override
 public void onTrade(String alias, double price, int size, TradeInfo tradeInfo) {
     InstrumentState st = state(alias);
     long now = provider.getCurrentTime();
     if (now < st.addonStartNs) st.addonStartNs = now;
     st.onTrade(price, size, tradeInfo.isBidAggressor, now);
 }

    // ---------------------------------------------------------------- settings panel

       // ---------------------------------------------------------------- settings panel

    @Override
    public StrategyPanel[] getCustomGuiFor(String alias, String name) {
        InstrumentState st = state(alias);
        StrategyPanel panel = new StrategyPanel("Stop/Iceberg Zones");
        panel.setLayout(new java.awt.GridBagLayout());
        ZoneSettings s = st.settings;

        JSpinner minSize = spinner(s.minEventSize, 1, 100000, 1);
        JSpinner thr = spinner(s.startVolumeThreshold, 1, 1e7, 5);
        JSpinner dur = spinner(s.minEventDurationSec, 0, 3600, 0.5);
        JSpinner half = spinner(s.halfLifeSec, 0.1, 3600, 0.5);
        JSpinner reset = spinner(s.resetRatioPct, 1, 99, 5);
        JSpinner atrLines = spinner(s.numAtrLines, 0, 6, 1);
        JSpinner atrPeriod = spinner(s.atrPeriod, 1, 200, 1);
        JSpinner maxZones = spinner(s.maxZones, 1, 500, 5);
        JCheckBox info = new JCheckBox("Info-Label über Zone anzeigen", s.showInfoLabel);

        Runnable apply = () -> {
            ZoneSettings n = new ZoneSettings();
            n.minEventSize = ((Number) minSize.getValue()).intValue();
            n.startVolumeThreshold = ((Number) thr.getValue()).doubleValue();
            n.minEventDurationSec = ((Number) dur.getValue()).doubleValue();
            n.halfLifeSec = ((Number) half.getValue()).doubleValue();
            n.resetRatioPct = ((Number) reset.getValue()).doubleValue();
            n.numAtrLines = ((Number) atrLines.getValue()).intValue();
            n.atrPeriod = ((Number) atrPeriod.getValue()).intValue();
            n.maxZones = ((Number) maxZones.getValue()).intValue();
            n.showInfoLabel = info.isSelected();
            st.applySettings(n);
            for (InstrumentState other : STATES.values()) {
                if (other != st) other.applySettings(n);
            }
        };
        for (JSpinner sp : new JSpinner[] {minSize, thr, dur, half, reset, atrLines, atrPeriod, maxZones}) {
            sp.addChangeListener(e -> apply.run());
        }
        info.addActionListener(e -> apply.run());

        int row = 0;
        addRow(panel, row++, "Min Event Size (Kontrakte):", minSize);
        addRow(panel, row++, "Start Volume Threshold:", thr);
        addRow(panel, row++, "Min Event Duration (Sek.):", dur);
        addRow(panel, row++, "Decay Half-Life (Sek.):", half);
        addRow(panel, row++, "Double-Spike Reset Ratio (%):", reset);
        addRow(panel, row++, "Number of ATR Lines:", atrLines);
        addRow(panel, row++, "ATR Period (5-Min Kerzen):", atrPeriod);
        addRow(panel, row++, "Max Zonen im Chart:", maxZones);

        java.awt.GridBagConstraints gbc = new java.awt.GridBagConstraints();
        gbc.gridx = 0;
        gbc.gridy = row;
        gbc.gridwidth = 2;
        gbc.anchor = java.awt.GridBagConstraints.WEST;
        gbc.insets = new java.awt.Insets(6, 4, 4, 4);
        panel.add(info, gbc);

        return new StrategyPanel[] {panel};
    }

    private static JSpinner spinner(double v, double min, double max, double step) {
        JSpinner sp = new JSpinner(new SpinnerNumberModel(v, min, max, step));
        sp.setPreferredSize(new java.awt.Dimension(85, 24));
        return sp;
    }

    private static void addRow(JPanel p, int row, String label, JSpinner sp) {
        java.awt.GridBagConstraints c1 = new java.awt.GridBagConstraints();
        c1.gridx = 0;
        c1.gridy = row;
        c1.weightx = 1.0;
        c1.anchor = java.awt.GridBagConstraints.WEST;
        c1.insets = new java.awt.Insets(3, 4, 3, 8);
        p.add(new JLabel(label), c1);

        java.awt.GridBagConstraints c2 = new java.awt.GridBagConstraints();
        c2.gridx = 1;
        c2.gridy = row;
        c2.anchor = java.awt.GridBagConstraints.EAST;
        c2.insets = new java.awt.Insets(3, 4, 3, 4);
        p.add(sp, c2);
    }


    // ---------------------------------------------------------------- painter

    @Override
    public ScreenSpacePainter createScreenSpacePainter(String indicatorName, String indicatorAlias,
            ScreenSpaceCanvasFactory canvasFactory) {
        return new ZonePainter(indicatorAlias, canvasFactory.createCanvas(ScreenSpaceCanvasType.HEATMAP));
    }

    private static final Color STOP_FILL = new Color(255, 70, 70, 55);
    private static final Color ICE_FILL = new Color(70, 140, 255, 55);
    private static final Color STOP_EDGE = new Color(255, 70, 70, 200);
    private static final Color ICE_EDGE = new Color(70, 140, 255, 200);
    private static final Color SELECT = new Color(255, 215, 0, 255);
    private static final Color ATR_UP = new Color(120, 220, 120, 190);
    private static final Color ATR_DN = new Color(240, 160, 80, 190);
    private static final Font FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 11);

    private final class ZonePainter implements ScreenSpacePainterAdapter, CanvasMouseListener {
        private final String alias;
        private final ScreenSpaceCanvas canvas;
        private final List<CanvasIcon> shown = new ArrayList<>();
        private final Map<Integer, PreparedImage> solidCache = new HashMap<>();
        private final Map<String, PreparedImage> textCache = new HashMap<>();

        private long timeLeft;
        private long timeWidth;
        private boolean viewportChanged = true;
        private long lastVersion = -1;
        private long lastRebuildMs;

        private Zone dragging; // zone whose right edge is being dragged

        private final KeyEventDispatcher keyDispatcher;

        ZonePainter(String alias, ScreenSpaceCanvas canvas) {
            this.alias = alias;
            this.canvas = canvas;
            this.keyDispatcher = e -> {
                if (e.getID() == KeyEvent.KEY_PRESSED
                        && (e.getKeyCode() == KeyEvent.VK_DELETE || e.getKeyCode() == KeyEvent.VK_BACK_SPACE)) {
                    if (KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof JTextComponent) {
                        return false; // never eat keys meant for text fields
                    }
                    ZoneStore store = state(alias).store;
                    long sel = store.getSelectedId();
                    if (sel >= 0) {
                        store.remove(sel);
                        return true;
                    }
                }
                return false;
            };
            canvas.addMouseListener(this);
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyDispatcher);
        }


        // ---- viewport callbacks
        @Override
        public void onHeatmapTimeLeft(long t) { timeLeft = t; viewportChanged = true; }

        @Override
        public void onHeatmapActiveTimeWidth(long w) { timeWidth = w; viewportChanged = true; }

        /** Called once per chart move; we only rebuild shapes when something changed (throttled). */
        @Override
        public void onMoveEnd() {
            InstrumentState st = state(alias);
            long nowMs = System.currentTimeMillis();
            boolean dirty = viewportChanged || st.store.version() != lastVersion;
            boolean live = st.store.hasAutoExtending() && nowMs - lastRebuildMs > 250;
            if (!dirty && !live) return;
            rebuild(st, nowMs * 1_000_000L);
            viewportChanged = false;
            lastVersion = st.store.version();
            lastRebuildMs = nowMs;
        }

        private void rebuild(InstrumentState st, long nowNs) {
            for (CanvasIcon i : shown) canvas.removeShape(i);
            shown.clear();
            if (timeWidth <= 0) return;

            long right = timeLeft + timeWidth;
            ZoneSettings s = st.settings;
            long selected = st.store.getSelectedId();

            for (Zone z : st.store.snapshot()) {
                long end = z.effectiveEndNs(nowNs);
                if (end < timeLeft || z.startTimeNs > right) continue;  // viewport culling

                long x1 = Math.max(z.startTimeNs, timeLeft);
                long x2 = Math.min(end, right);
                int low = (int) Math.round(z.lowLevel);
                int high = (int) Math.round(z.highLevel);
                boolean sel = z.id == selected;
                boolean ice = z.origin == Zone.Kind.ICEBERG;

                // zone rectangle
                add(solid(ice ? ICE_FILL : STOP_FILL), tx(x1), py(high, -0), tx(x2), py(low, 0));
                // edges (highlighted when selected)
                Color edge = sel ? SELECT : (ice ? ICE_EDGE : STOP_EDGE);
                int w = sel ? 2 : 1;
                hLine(edge, x1, x2, high, w);
                hLine(edge, x1, x2, low, w);
                add(solid(edge), pxo(tx(x1), -w), py(high, 0), pxo(tx(x1), w), py(low, 0));
                add(solid(edge), pxo(tx(x2), -w), py(high, 0), pxo(tx(x2), w), py(low, 0));

                // ATR lines + labels (frozen ATR)
                int atr = (int) Math.max(1, Math.round(z.frozenAtrLevels));
                for (int k = 1; k <= s.numAtrLines; k++) {
                    hLine(ATR_UP, x1, x2, high + k * atr, 1);
                    label("+" + k + " ATR", ATR_UP, x2, high + k * atr, true);
                    hLine(ATR_DN, x1, x2, low - k * atr, 1);
                    label("-" + k + " ATR", ATR_DN, x2, low - k * atr, true);
                }

                if (s.showInfoLabel) {
                    double pips = st.pips;
                    String l1 = String.format("Range: %.2f Pts (%d Ticks)", (z.highLevel - z.lowLevel) * pips,
                            (int) Math.round(z.highLevel - z.lowLevel));
                    String l2 = String.format("Stops: %d (%d Vol) | Icebergs: %d (%d Vol)",
                            z.stopCount, z.stopVolume, z.icebergCount, z.icebergVolume);
                    label(l2, Color.WHITE, x1, high, false);
                    label(l1, Color.WHITE, x1, high, false, 1);
                }
            }
        }

        // ---- shape helpers (data coords -> canvas coords)
        private HorizontalCoordinate tx(long t) {
            return new RelativeDataHorizontalCoordinate(RelativeDataHorizontalCoordinate.HORIZONTAL_DATA_ZERO, t);
        }

        private VerticalCoordinate py(int level, int pixelOffset) {
            VerticalCoordinate y = new RelativeDataVerticalCoordinate(RelativeDataVerticalCoordinate.VERTICAL_DATA_ZERO, level);
            return pixelOffset == 0 ? y : new RelativePixelVerticalCoordinate(y, pixelOffset);
        }

        private HorizontalCoordinate pxo(HorizontalCoordinate x, int px) {
            return new RelativePixelHorizontalCoordinate(x, px);
        }

        private void add(PreparedImage img, HorizontalCoordinate x1, VerticalCoordinate y1,
                HorizontalCoordinate x2, VerticalCoordinate y2) {
            CanvasIcon icon = new CanvasIcon(img, x1, y1, x2, y2);
            canvas.addShape(icon);
            shown.add(icon);
        }

        private void hLine(Color c, long t1, long t2, int level, int widthPx) {
            add(solid(c), tx(t1), py(level, -widthPx), tx(t2), py(level, widthPx));
        }

        private void label(String text, Color c, long t, int level, boolean rightOf) { label(text, c, t, level, rightOf, 0); }

        /** rightOf: label sits right of x, vertically centred on level. Otherwise it sits above level, 'row' lines up. */
        private void label(String text, Color c, long t, int level, boolean rightOf, int row) {
            PreparedImage img = text(text, c);
            int w = img.getReadOnlyImage().getWidth();
            int h = img.getReadOnlyImage().getHeight();
            HorizontalCoordinate x = tx(t);
            if (rightOf) {
                add(img, pxo(x, 4), py(level, -h / 2), pxo(x, 4 + w), py(level, h / 2));
            } else {
                int bottom = -2 - row * (h + 1) - (row == 0 ? 0 : 0);
                // row 0 is the lower line, row 1 the one above it
                add(img, pxo(x, 2), py(level, bottom - h), pxo(x, 2 + w), py(level, bottom));
            }
        }

        private PreparedImage solid(Color c) {
            return solidCache.computeIfAbsent(c.getRGB(), k -> {
                BufferedImage bi = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = bi.createGraphics();
                g.setColor(c);
                g.fillRect(0, 0, 2, 2);
                g.dispose();
                return new PreparedImage(bi);
            });
        }

        private PreparedImage text(String s, Color c) {
            if (textCache.size() > 400) textCache.clear();
            return textCache.computeIfAbsent(s + "|" + c.getRGB(), k -> {
                BufferedImage scratch = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
                Graphics2D sg = scratch.createGraphics();
                sg.setFont(FONT);
                FontMetrics fm = sg.getFontMetrics();
                int w = fm.stringWidth(s) + 4, h = fm.getHeight();
                sg.dispose();
                BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = bi.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setFont(FONT);
                g.setColor(c);
                g.drawString(s, 2, fm.getAscent());
                g.dispose();
                return new PreparedImage(bi);
            });
        }

        // ---------------------------------------------------------------- mouse

        private double dataX(CanvasMouseEvent e) {
            CompositeHorizontalCoordinate x = e.getX(RelativeDataHorizontalCoordinate.HORIZONTAL_DATA_ZERO, CoordinateRequestType.DATA);
            return x.timeX;
        }

        private double dataY(CanvasMouseEvent e) {
            CompositeVerticalCoordinate y = e.getY(RelativeDataVerticalCoordinate.VERTICAL_DATA_ZERO, CoordinateRequestType.DATA);
            return y.dataY;
        }

        private Zone hit(CanvasMouseEvent e) {
            double t = dataX(e), lvl = dataY(e);
           long now = provider.getCurrentTime();

            double tol = timeWidth * 0.012; // ~edge grab tolerance
            List<Zone> zs = state(alias).store.snapshot();
            for (int i = zs.size() - 1; i >= 0; i--) { // newest on top
                Zone z = zs.get(i);
                if (t >= z.startTimeNs - tol && t <= z.effectiveEndNs(now) + tol
                        && lvl >= z.lowLevel - 0.5 && lvl <= z.highLevel + 0.5) return z;
            }
            return null;
        }

        private boolean nearRightEdge(Zone z, CanvasMouseEvent e) {
            long now = System.currentTimeMillis() * 1_000_000L;
            return Math.abs(dataX(e) - z.effectiveEndNs(now)) <= timeWidth * 0.012;
        }

        @Override
        public int getEventScore(CanvasMouseEvent e) {
            if (dragging != null) return MouseModuleScore.GRAPH_LAYERS_MODULES_MAX.score + 1;
            MouseEvent me = e.sourceEvent;
            boolean press = me.getID() == MouseEvent.MOUSE_PRESSED || me.getID() == MouseEvent.MOUSE_CLICKED
                    || me.getID() == MouseEvent.MOUSE_RELEASED;
            boolean menu = SwingUtilities.isRightMouseButton(me);
            if (!(press || menu) || timeWidth <= 0) return MouseModuleScore.NONE.score;
            return hit(e) != null ? MouseModuleScore.GRAPH_LAYERS_MODULES_MAX.score + 1 : MouseModuleScore.NONE.score;
        }

        @Override
        public void mousePressed(CanvasMouseEvent e) {
            if (!SwingUtilities.isLeftMouseButton(e.sourceEvent)) return;
            Zone z = hit(e);
            ZoneStore store = state(alias).store;
            if (z == null) { store.setSelectedId(-1); return; }
            if (e.sourceEvent.isAltDown()) { store.remove(z.id); return; }
            if (e.sourceEvent.isShiftDown()) { z.cutAt((long) dataX(e)); store.touch(); return; }
            store.setSelectedId(z.id);
            if (nearRightEdge(z, e)) dragging = z;
        }

        @Override
        public void mouseDragged(CanvasMouseEvent e) {
            if (dragging == null) return;
            dragging.cutAt((long) dataX(e));   // manual drag: auto-extend off, edge follows the mouse
            state(alias).store.touch();
        }

        @Override
        public void mouseReleased(CanvasMouseEvent e) { dragging = null; }

        public List<JMenuItem> getMenuItems(CanvasMouseEvent e) {
            List<JMenuItem> items = new ArrayList<>();
            Zone z = hit(e);
            if (z == null) return items;
            final long clickTime = (long) dataX(e);
            ZoneStore store = state(alias).store;
            JMenuItem cut = new JMenuItem("Diese Zone hier cutten");
            cut.addActionListener(a -> { z.cutAt(clickTime); store.touch(); });
            JMenuItem del = new JMenuItem("Diese Zone löschen");
            del.addActionListener(a -> store.remove(z.id));
            items.add(cut);
            items.add(del);
            return items;
        }

        public void dispose() {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyDispatcher);
            for (CanvasIcon i : shown) canvas.removeShape(i);
            shown.clear();
            canvas.dispose();
        }
    }
}
