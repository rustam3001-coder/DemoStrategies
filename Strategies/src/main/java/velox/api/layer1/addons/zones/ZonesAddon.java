package velox.api.layer1.addons.zones;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;

import velox.api.layer1.Layer1ApiAdminAdapter;
import velox.api.layer1.Layer1ApiDataAdapter;
import velox.api.layer1.Layer1ApiFinishable;
import velox.api.layer1.Layer1ApiInstrumentAdapter;
import velox.api.layer1.Layer1ApiMboDataAdapter;
import velox.api.layer1.Layer1ApiProvider;
import velox.api.layer1.Layer1CustomPanelsGetter;
import velox.api.layer1.annotations.Layer1ApiVersion;
import velox.api.layer1.annotations.Layer1ApiVersionValue;
import velox.api.layer1.annotations.Layer1Attachable;
import velox.api.layer1.annotations.Layer1StrategyName;
import velox.api.layer1.common.ListenableHelper;
import velox.api.layer1.common.Log;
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
import velox.gui.StrategyPanel;

/**
 * Draws trade-derived stop & iceberg zones with frozen ATR levels on the main chart.
 * All geometry is stored as (nanosecond time, price level) and mapped through Bookmap's DATA coordinates.
 */
@Layer1Attachable
@Layer1StrategyName("Stop/Iceberg Zones")
@Layer1ApiVersion(Layer1ApiVersionValue.VERSION2)
public class ZonesAddon implements
        Layer1ApiAdminAdapter,
        Layer1ApiDataAdapter,
        Layer1ApiMboDataAdapter,
        Layer1ApiInstrumentAdapter,
        Layer1ApiFinishable,
        Layer1CustomPanelsGetter,
        ScreenSpacePainterFactory {

    private static final String USER_NAME = "Stop/Iceberg Zones";

    /** Static on purpose: zones survive disable/enable and chart re-creation inside the same Bookmap session. */
    private static final Map<String, InstrumentState> STATES = new ConcurrentHashMap<>();

    private final Layer1ApiProvider provider;
    private volatile boolean painterRegistered;
    private volatile boolean tradeLogged;
    /** null when the SIT connection is switched off (default) or its libraries are missing. */
    private final SitEventSource sit;

    public ZonesAddon(Layer1ApiProvider provider) {
        this.provider = provider;
        SitEventSource s = null;
        if (GlobalConfig.useSit()) {
            try {
                s = new SitEventSource(provider, USER_NAME, getClass(),
                        (alias, kind, priceLevel, rawSize, bid, timeNs, key) -> state(alias).onBroadcastEvent(kind, priceLevel, rawSize, bid, timeNs, key));
            } catch (Throwable e) {
                Log.info("ZonesAddon: SIT connection not available: " + e);
            }
        } else {
            Log.info("ZonesAddon: SIT connection is switched off (global.properties: useSit=false)");
        }
        this.sit = s;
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
                Log.info("ZonesAddon: chain created, registering painter");
                if (sit != null) sit.start();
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
        if (sit != null) sit.finish();
        if (painterRegistered) {
            painterRegistered = false;
            provider.sendUserMessage(Layer1ApiUserMessageModifyScreenSpacePainter
                    .builder(ZonesAddon.class, USER_NAME).setIsAdd(false).build());
        }
    }

    @Override
    public void onInstrumentAdded(String alias, InstrumentInfo info) {
        InstrumentState st = state(alias);
        st.pips = info.pips;    // tick size in price units (e.g. 0.25 for NQ/ES)
        st.sizeMultiplier = info.sizeMultiplier;
        if (sit != null) {
            st.sitConnected = sit::isConnected;
            sit.addAlias(alias);
        }
    }

    @Override
    public void onInstrumentRemoved(String alias) {
        // keep the state on purpose (zones are retained across instrument/chart switches)
    }

    // ---------------------------------------------------------------- data thread

    @Override
    public void onTrade(String alias, double price, int size, TradeInfo tradeInfo) {
        if (!tradeLogged) {
            tradeLogged = true;
            Log.info("ZonesAddon: first trade alias=" + alias + " price=" + price);
        }
        InstrumentState st = state(alias);
        long now = provider.getCurrentTime();
        if (now < st.addonStartNs) st.addonStartNs = now;
        if (tradeInfo == null) {
            st.onTrade(price, size, false, now, null, null, false, false);
        } else {
            st.onTrade(price, size, tradeInfo.isBidAggressor, now, tradeInfo.aggressorOrderId, tradeInfo.passiveOrderId,
                    tradeInfo.isExecutionStart, tradeInfo.isExecutionEnd);
        }
    }

    // ---------------------------------------------------------------- MBO events (own stop/iceberg detection)

    @Override
    public void onMboSend(String alias, String orderId, boolean isBid, int price, int size) {
        state(alias).onMboSend(orderId, isBid, price, size, provider.getCurrentTime());
    }

    @Override
    public void onMboReplace(String alias, String orderId, int price, int size) {
        state(alias).onMboReplace(orderId, price, size, provider.getCurrentTime());
    }

    @Override
    public void onMboCancel(String alias, String orderId) {
        state(alias).onMboCancel(orderId, provider.getCurrentTime());
    }

    // ---------------------------------------------------------------- settings panel

    @Override
    public StrategyPanel[] getCustomGuiFor(String alias, String name) {
        Log.info("ZonesAddon: getCustomGuiFor alias=" + alias);
        return new SettingsPanels(state(alias), sit == null ? () -> false : sit::isConnected).build();
    }

    // ---------------------------------------------------------------- painter

    @Override
    public ScreenSpacePainter createScreenSpacePainter(String indicatorName, String indicatorAlias,
            ScreenSpaceCanvasFactory canvasFactory) {
        Log.info("ZonesAddon: createScreenSpacePainter alias=" + indicatorAlias);
        return new ZonePainter(indicatorAlias, canvasFactory.createCanvas(ScreenSpaceCanvasType.HEATMAP));
    }

    private static final Color SELECT = new Color(255, 215, 0, 255);

    private static Color argb(int rgb, int opacityPct) {
        int a = Math.max(0, Math.min(255, (int) Math.round(opacityPct * 2.55)));
        return new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, a);
    }

    /** A press-release counts as a drag (and creates a zone) only if the mouse moved at least this many pixels. */
    static final int DRAG_MIN_PIXELS = 5;

    static boolean isDrag(int dxPixels, int dyPixels) {
        return dxPixels * dxPixels + dyPixels * dyPixels >= DRAG_MIN_PIXELS * DRAG_MIN_PIXELS;
    }

    private final class ZonePainter implements ScreenSpacePainterAdapter, CanvasMouseListener {
        private final String alias;
        private final ScreenSpaceCanvas canvas;
        private final List<CanvasIcon> shown = new ArrayList<>();
        private final Map<Integer, PreparedImage> solidCache = new HashMap<>();
        private final Map<String, PreparedImage> textCache = new HashMap<>();

        private long timeLeft;
        private long timeWidth;
        private long timeFullWidth;
        private boolean viewportChanged = true;
        private long lastVersion = -1;
        private long lastRebuildMs;

        private Zone dragging;                 // zone whose right edge is being dragged

        // manual drawing (F1-F4 armed, then press-drag-release)
        private volatile Zone.Kind armedKind;
        private volatile Zone.Side armedSide;
        private boolean drawing;
        private long drawT1, drawT2;
        private java.awt.Point drawPressPx;
        private double drawL1, drawL2;
        private volatile long lastHoverMs;
        private volatile java.awt.Component lastComponent;

        // T / B held (zone height with the mouse wheel)
        private volatile boolean tHeld;
        private volatile boolean bHeld;

        private final KeyEventDispatcher keyDispatcher;

        ZonePainter(String alias, ScreenSpaceCanvas canvas) {
            this.alias = alias;
            this.canvas = canvas;
            this.keyDispatcher = this::onKey;
            canvas.addMouseListener(this);
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyDispatcher);
        }

        private boolean onKey(KeyEvent e) {
            boolean pressed = e.getID() == KeyEvent.KEY_PRESSED;
            boolean released = e.getID() == KeyEvent.KEY_RELEASED;
            if (!pressed && !released) return false;
            if (KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof JTextComponent) {
                return false; // never eat keys meant for text fields
            }
            int code = e.getKeyCode();
            if (code == KeyEvent.VK_T) { tHeld = pressed; return false; }
            if (code == KeyEvent.VK_B) { bHeld = pressed; return false; }
            if (!pressed) return false;

            InstrumentState st = state(alias);
            ZoneStore store = st.store;
            if (code == KeyEvent.VK_ESCAPE && (armedKind != null || drawing)) {
                disarm();
                return true;
            }
            if (code == KeyEvent.VK_ESCAPE && store.getSelectedId() >= 0) {
                store.setSelectedId(-1);          // deselect (the key is not consumed)
                return false;
            }
            if (code == KeyEvent.VK_DELETE || code == KeyEvent.VK_BACK_SPACE) {
                long sel = store.getSelectedId();
                if (sel >= 0) {
                    store.remove(sel);   // the ATR lines belong to the zone and are drawn from it, so they go with it
                    return true;
                }
                return false;
            }
            // manual drawing keys only count while the mouse recently was over the chart
            if (System.currentTimeMillis() - lastHoverMs > 3000) return false;
            ZoneSettings s = st.settings;
            String key = KeyEvent.getKeyText(code);
            if (key.equalsIgnoreCase(s.keyBuyIceberg)) { arm(Zone.Kind.ICEBERG, Zone.Side.BUY); return true; }
            if (key.equalsIgnoreCase(s.keySellIceberg)) { arm(Zone.Kind.ICEBERG, Zone.Side.SELL); return true; }
            if (key.equalsIgnoreCase(s.keyBuyStop)) { arm(Zone.Kind.STOP, Zone.Side.BUY); return true; }
            if (key.equalsIgnoreCase(s.keySellStop)) { arm(Zone.Kind.STOP, Zone.Side.SELL); return true; }
            return false;
        }

        private void arm(Zone.Kind kind, Zone.Side side) {
            armedKind = kind;
            armedSide = side;
            drawing = false;
            java.awt.Component c = lastComponent;
            if (c != null) c.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.CROSSHAIR_CURSOR));
            Log.info("ZonesAddon: manual drawing armed: " + side + " " + kind);
        }

        private void disarm() {
            armedKind = null;
            armedSide = null;
            drawing = false;
            java.awt.Component c = lastComponent;
            if (c != null) c.setCursor(java.awt.Cursor.getDefaultCursor());
            viewportChanged = true;
        }

        // ---- viewport callbacks
        @Override
        public void onHeatmapTimeLeft(long t) { timeLeft = t; viewportChanged = true; }

        @Override
        public void onHeatmapActiveTimeWidth(long w) { timeWidth = w; viewportChanged = true; }

        /** Width of the heatmap including the empty part to the right of "now". */
        @Override
        public void onHeatmapFullTimeWidth(long w) { timeFullWidth = w; viewportChanged = true; }

        /** Time at the right edge of the chart area; open zones are drawn up to here. */
        private long rightEdge() { return timeLeft + Math.max(timeWidth, timeFullWidth); }

        /** Called once per chart move; we only rebuild shapes when something changed (throttled). */
        @Override
        public void onMoveEnd() {
            InstrumentState st = state(alias);
            ZoneSettings s = st.settings;
            long nowMs = System.currentTimeMillis();
            boolean dirty = viewportChanged || st.store.version() != lastVersion;
            if (!dirty) return;
            rebuild(st, provider.getCurrentTime());
            viewportChanged = false;
            lastVersion = st.store.version();
            lastRebuildMs = nowMs;
        }

        private void drawZoneBox(Zone.Kind kind, Zone.Side side, long start, long end, int low, int high, boolean selected,
                int alphaBoost, ZoneSettings s) {
            ZoneSettings.Style zs = kind == Zone.Kind.ICEBERG ? s.icebergZone : s.stopZone;
            long x1 = Math.max(start, timeLeft);
            long x2 = Math.min(end, rightEdge());
            if (x2 <= x1) return;
            add(solid(argb(zs.rgb, Math.min(100, zs.alphaPct + alphaBoost))), tx(x1), py(high, 3), tx(x2), py(low, -3));
            Color edge = selected ? SELECT : argb(zs.rgb, Math.min(100, Math.max(60, zs.alphaPct * 3)));
            int w = s.zoneLineWidth + (selected ? 1 : 0);
            ZoneSettings.LineKind lk = s.lineFor(side);
            styledLine(edge, x1, x2, high, w, lk);
            styledLine(edge, x1, x2, low, w, lk);
            add(solid(edge), pxo(tx(x1), -w), py(high, 0), pxo(tx(x1), w), py(low, 0));
            add(solid(edge), pxo(tx(x2), -w), py(high, 0), pxo(tx(x2), w), py(low, 0));
        }

        private void rebuild(InstrumentState st, long nowNs) {
            for (CanvasIcon i : shown) canvas.removeShape(i);
            shown.clear();
            if (timeWidth <= 0) return;

            long right = rightEdge();
            ZoneSettings s = st.settings;
            long selected = st.store.getSelectedId();
            Color atrColor = argb(s.atrLine.rgb, s.atrLine.alphaPct);
            Color textColor = argb(s.labelText.rgb, s.labelText.alphaPct);
            int fs = s.labelFontSize;
            double[] mult = s.atrMultiplierValues();

            for (Zone z : st.store.snapshot()) {
                if (!z.manual && !s.enabled(z.kind)) continue;
                long end = z.displayEndNs(right);
                if (end < timeLeft || z.startNs > right) continue;  // viewport culling

                int low = (int) Math.round(z.lowLevel);
                int high = (int) Math.round(z.highLevel);
                drawZoneBox(z.kind, z.side, z.startNs, end, low, high, z.id == selected, 0, s);
                long x1 = Math.max(z.startNs, timeLeft);
                long x2 = Math.min(end, right);
                if (x2 <= x1) continue;

                // ATR lines + labels: always derived from the zone's current edges, start and end
                if (s.atrEnabled) {
                    for (double m : mult) {
                        int d = (int) Math.max(1, Math.round(m * z.frozenAtrLevels));
                        String name = (m == Math.rint(m) ? String.valueOf((long) m) : String.valueOf(m)) + " ATR";
                        styledLine(atrColor, x1, x2, high + d, s.atrLineWidth, s.atrLine.line);
                        label("+" + name, textColor, x2, high + d, RIGHT_OF, 0, fs);
                        styledLine(atrColor, x1, x2, low - d, s.atrLineWidth, s.atrLine.line);
                        label("-" + name, textColor, x2, low - d, RIGHT_OF, 0, fs);
                    }
                }

                if (s.showInfoLabel) {
                    int ticks = (int) Math.round(z.highLevel - z.lowLevel);
                    String l1 = String.format("%s%s | %d Ticks (%.2f Pts)", z.typeName(), z.manual ? " (manuell)" : "",
                            ticks, ticks * st.pips);
                    label(l1, textColor, x2, high, ABOVE_RIGHT_ALIGNED, 0, fs);
                    if (!z.manual) {
                        label(String.format("%d Events | %d Vol", z.count, z.volume), textColor, x2, high,
                                ABOVE_RIGHT_ALIGNED, 1, fs);
                    }
                }
            }

            // preview while drawing
            if (drawing && armedKind != null) {
                long a = Math.min(drawT1, drawT2);
                long b = Math.max(drawT1, drawT2);
                int lo = (int) Math.round(Math.min(drawL1, drawL2));
                int hi = (int) Math.round(Math.max(drawL1, drawL2));
                drawZoneBox(armedKind, armedSide, a, Math.max(b, a + 1), lo, hi, false, 20, s);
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

        /**
         * Horizontal line in the requested style. Dashes/dots are built from short segments in TIME coordinates,
         * anchored to absolute multiples of the period so the pattern does not wobble while scrolling.
         * Segment count per line is capped to keep the shape count (and repaint cost) bounded.
         */
        private void styledLine(Color c, long t1, long t2, int level, int widthPx, ZoneSettings.LineKind kind) {
            if (kind == ZoneSettings.LineKind.SOLID || timeWidth <= 0) {
                hLine(c, t1, t2, level, widthPx);
                return;
            }
            long dash = Math.max(1L, kind == ZoneSettings.LineKind.DASHED ? timeWidth / 90 : timeWidth / 260);
            long gap = kind == ZoneSettings.LineKind.DASHED ? Math.max(1L, dash * 6 / 10) : dash * 2;
            long period = dash + gap;
            long s = Math.floorDiv(t1, period) * period;
            int count = 0;
            for (; s < t2 && count < 200; s += period, count++) {
                long a = Math.max(s, t1);
                long b = Math.min(s + dash, t2);
                if (b > a) hLine(c, a, b, level, widthPx);
            }
        }

        private static final int RIGHT_OF = 0;
        private static final int ABOVE_RIGHT_ALIGNED = 1;

        /**
         * RIGHT_OF: label sits right of t, vertically centred on level.
         * ABOVE_RIGHT_ALIGNED: label ends at t (right-aligned) and sits above level; row 1 is one line higher.
         */
        private void label(String text, Color c, long t, int level, int mode, int row, int fontSize) {
            PreparedImage img = text(text, c, fontSize);
            int w = img.getReadOnlyImage().getWidth();
            int h = img.getReadOnlyImage().getHeight();
            HorizontalCoordinate x = tx(t);
            if (mode == RIGHT_OF) {
                add(img, pxo(x, 4), py(level, -h / 2), pxo(x, 4 + w), py(level, h / 2));
            } else {
                int lower = 3 + row * (h + 1);
                add(img, pxo(x, -w), py(level, lower), x, py(level, lower + h));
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

        private PreparedImage text(String s, Color c, int fontSize) {
            if (textCache.size() > 400) textCache.clear();
            return textCache.computeIfAbsent(s + "|" + c.getRGB() + "|" + fontSize, k -> {
                Font font = new Font(Font.SANS_SERIF, Font.BOLD, fontSize);
                BufferedImage scratch = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
                Graphics2D sg = scratch.createGraphics();
                sg.setFont(font);
                FontMetrics fm = sg.getFontMetrics();
                int w = fm.stringWidth(s) + 8, h = fm.getHeight() + 2;
                sg.dispose();
                BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = bi.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setColor(new Color(0, 0, 0, 150));          // dark backing so the text stays readable on the heatmap
                g.fillRoundRect(0, 0, w, h, 6, 6);
                g.setFont(font);
                g.setColor(c);
                g.drawString(s, 4, fm.getAscent() + 1);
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
            ZoneSettings s = state(alias).settings;
            double tol = timeWidth * 0.012; // ~edge grab tolerance
            List<Zone> zs = state(alias).store.snapshot();
            for (int i = zs.size() - 1; i >= 0; i--) { // newest on top
                Zone z = zs.get(i);
                if (!z.manual && !s.enabled(z.kind)) continue; // hidden zones are not clickable
                if (t >= z.startNs - tol && t <= z.displayEndNs(rightEdge()) + tol
                        && lvl >= z.lowLevel - 0.5 && lvl <= z.highLevel + 0.5) return z;
            }
            return null;
        }

        private boolean nearRightEdge(Zone z, CanvasMouseEvent e) {
            long now = provider.getCurrentTime();
            return !z.isOpen() && Math.abs(dataX(e) - z.getEndNs()) <= timeWidth * 0.012;
        }

        /** The zone the wheel changes: the selected one. */
        private Zone selectedZone() {
            ZoneStore store = state(alias).store;
            long sel = store.getSelectedId();
            return sel < 0 ? null : store.byId(sel);
        }

        /**
         * Bookmap hands press/drag events to the module that gained focus. Like Bookmap's own mouse demo we ask for
         * focus on HOVER (no button) and on right click while the pointer is over a zone. While a manual zone is armed we
         * take every event (press, drag, release). While T or B is held and a zone is selected we take the wheel.
         */
        @Override
        public int getEventScore(CanvasMouseEvent e) {
            lastHoverMs = System.currentTimeMillis();
            lastComponent = e.sourceEvent.getComponent();
            int top = MouseModuleScore.GRAPH_LAYERS_MODULES_MAX.score + 1;
            if (armedKind != null || drawing) return top;
            if (dragging != null) return top;
            if (timeWidth <= 0) return MouseModuleScore.NONE.score;
            MouseEvent me = e.sourceEvent;
            if (me instanceof MouseWheelEvent) {
                return (tHeld || bHeld) && selectedZone() != null ? top : MouseModuleScore.NONE.score;
            }
            boolean hover = me.getID() != MouseEvent.MOUSE_DRAGGED && me.getClickCount() == 0;
            boolean menu = SwingUtilities.isRightMouseButton(me);
            boolean press = me.getID() == MouseEvent.MOUSE_PRESSED && SwingUtilities.isLeftMouseButton(me);
            if (!(hover || menu || press)) return MouseModuleScore.NONE.score;
            return hit(e) != null ? top : MouseModuleScore.NONE.score;
        }

        @Override
        public void mousePressed(CanvasMouseEvent e) {
            if (!SwingUtilities.isLeftMouseButton(e.sourceEvent)) return;
            ZoneStore store = state(alias).store;
            if (armedKind != null) {                       // start of a manual zone
                drawT1 = drawT2 = (long) dataX(e);
                drawL1 = drawL2 = dataY(e);
                drawPressPx = e.sourceEvent.getPoint();
                drawing = true;
                viewportChanged = true;
                return;
            }
            Zone z = hit(e);
            Log.info("ZonesAddon[" + alias + "]: mouse press, zone hit=" + (z == null ? "none" : z.typeName() + " #" + z.id));
            if (z == null) { store.setSelectedId(-1); return; }
            if (e.sourceEvent.isAltDown()) { store.remove(z.id); return; }
            if (e.sourceEvent.isShiftDown()) { z.setManualEnd((long) dataX(e)); store.touch(); return; }
            store.setSelectedId(z.id);
            if (nearRightEdge(z, e)) dragging = z;
        }

        @Override
        public void mouseDragged(CanvasMouseEvent e) {
            if (drawing) {
                drawT2 = (long) dataX(e);
                drawL2 = dataY(e);
                viewportChanged = true;
                return;
            }
            if (dragging == null) return;
            dragging.setManualEnd((long) dataX(e));   // manual edge: overrides the automatic end of this zone
            state(alias).store.touch();
        }

        @Override
        public void mouseReleased(CanvasMouseEvent e) {
            if (drawing && armedKind != null) {
                finishManualZone(e);
                return;
            }
            dragging = null;
        }

        private void finishManualZone(CanvasMouseEvent e) {
            java.awt.Point rel = e.sourceEvent.getPoint();
            boolean dragged = drawPressPx != null && isDrag(rel.x - drawPressPx.x, rel.y - drawPressPx.y);
            drawing = false;
            viewportChanged = true;
            if (!dragged) return;   // a plain click creates nothing; the drawing key stays armed (Esc cancels)

            drawT2 = (long) dataX(e);
            drawL2 = dataY(e);
            InstrumentState st = state(alias);
            long start = Math.min(drawT1, drawT2);
            int lo = (int) Math.round(Math.min(drawL1, drawL2));
            int hi = (int) Math.round(Math.max(drawL1, drawL2));
            Zone z = new Zone(st.store.nextId(), armedKind, armedSide, true, start, lo, hi, st.atr.current(), 0, 0);
            z.setInitialEnd(Zone.OPEN);        // the dragged zone is open to the right
            st.store.addZone(z, st.settings.autoCut, Math.max(start, provider.getCurrentTime()));
            disarm();
        }

        @Override
        public void mouseWheelMoved(CanvasMouseEvent e) {
            if (!(tHeld || bHeld)) return;
            Zone z = selectedZone();
            if (z == null || !(e.sourceEvent instanceof MouseWheelEvent)) return;
            int rot = ((MouseWheelEvent) e.sourceEvent).getWheelRotation();
            if (rot == 0) return;
            int dir = rot < 0 ? 1 : -1;        // wheel up = +1 tick, wheel down = -1 tick (one tick per wheel event)
            if (tHeld) z.moveHigh(dir); else z.moveLow(dir);
            state(alias).store.touch();
        }

        @Override
        public void onFocusLost() {
            tHeld = false;
            bHeld = false;
        }

        @Override
        public void mouseExited(CanvasMouseEvent e) {
            tHeld = false;
            bHeld = false;
        }

        public List<JMenuItem> getMenuItems(CanvasMouseEvent e) {
            List<JMenuItem> items = new ArrayList<>();
            Zone z = hit(e);
            if (z == null) return items;
            final long clickTime = (long) dataX(e);
            ZoneStore store = state(alias).store;
            JMenuItem cut = new JMenuItem("Diese Zone hier cutten");
            cut.addActionListener(a -> { z.setManualEnd(clickTime); store.touch(); });
            JMenuItem open = new JMenuItem("Zone nach rechts verlängern (offen)");
            open.addActionListener(a -> { z.setManualOpen(); store.touch(); });
            JMenuItem del = new JMenuItem("Diese Zone löschen");
            del.addActionListener(a -> store.remove(z.id));
            JMenuItem desel = new JMenuItem("Auswahl aufheben");
            desel.addActionListener(a -> store.setSelectedId(-1));
            items.add(cut);
            items.add(open);
            items.add(del);
            items.add(desel);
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
