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
                        (alias, kind, priceLevel, rawSize, bid, timeNs, key) -> state(alias).onBroadcastEvent(kind, priceLevel, rawSize, timeNs, key));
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
            st.onTrade(price, size, false, now);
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
            ZoneSettings s = st.settings;
            boolean styled = s.stopZone.line != ZoneSettings.LineKind.SOLID
                    || s.icebergZone.line != ZoneSettings.LineKind.SOLID
                    || s.atrLine.line != ZoneSettings.LineKind.SOLID;
            long minIntervalMs = styled ? 600 : 250;
            long nowMs = System.currentTimeMillis();
            boolean dirty = viewportChanged || st.store.version() != lastVersion;
            boolean live = st.store.hasAutoExtending() && nowMs - lastRebuildMs > minIntervalMs;
            if (!dirty && !live) return;
            rebuild(st, provider.getCurrentTime());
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
            Color atrColor = argb(s.atrLine.rgb, s.atrLine.alphaPct);
            Color textColor = argb(s.labelText.rgb, s.labelText.alphaPct);
            int fs = s.labelFontSize;

            for (Zone z : st.store.snapshot()) {
                boolean ice = z.origin == Zone.Kind.ICEBERG;
                if (ice && !s.enableIcebergs) continue;
                if (!ice && !s.enableStops) continue;

                long end = z.effectiveEndNs(nowNs);
                if (end < timeLeft || z.startTimeNs > right) continue;  // viewport culling

                ZoneSettings.Style zs = ice ? s.icebergZone : s.stopZone;
                long x1 = Math.max(z.startTimeNs, timeLeft);
                long x2 = Math.min(end, right);
                int low = (int) Math.round(z.lowLevel);
                int high = (int) Math.round(z.highLevel);
                boolean sel = z.id == selected;

                // zone rectangle
                add(solid(argb(zs.rgb, zs.alphaPct)), tx(x1), py(high, 3), tx(x2), py(low, -3)); // 3 px padding so one-tick zones stay visible

                // borders (highlighted when selected)
                Color edge = sel ? SELECT : argb(zs.rgb, Math.min(100, Math.max(60, zs.alphaPct * 3)));
                int w = sel ? 2 : 1;
                styledLine(edge, x1, x2, high, w, zs.line);
                styledLine(edge, x1, x2, low, w, zs.line);
                add(solid(edge), pxo(tx(x1), -w), py(high, 0), pxo(tx(x1), w), py(low, 0));
                add(solid(edge), pxo(tx(x2), -w), py(high, 0), pxo(tx(x2), w), py(low, 0));

                // ATR lines + labels (ATR frozen when the zone was closed)
                int atr = (int) Math.max(1, Math.round(z.frozenAtrLevels));
                for (int k = 1; k <= s.numAtrLines; k++) {
                    styledLine(atrColor, x1, x2, high + k * atr, 1, s.atrLine.line);
                    label("+" + k + " ATR", textColor, x2, high + k * atr, RIGHT_OF, 0, fs);
                    styledLine(atrColor, x1, x2, low - k * atr, 1, s.atrLine.line);
                    label("-" + k + " ATR", textColor, x2, low - k * atr, RIGHT_OF, 0, fs);
                }

                if (s.showInfoLabel) {
                    double pips = st.pips;
                    String l1 = String.format("Range: %.2f Pts (%d Ticks)", (z.highLevel - z.lowLevel) * pips,
                            (int) Math.round(z.highLevel - z.lowLevel));
                    String l2 = String.format("Stops: %d (%d Vol) | Icebergs: %d (%d Vol)",
                            z.stopCount, z.stopVolume, z.icebergCount, z.icebergVolume);
                    // right-aligned at the zone's right edge, above the zone: counts below, range on top
                    label(l2, textColor, x2, high, ABOVE_RIGHT_ALIGNED, 0, fs);
                    label(l1, textColor, x2, high, ABOVE_RIGHT_ALIGNED, 1, fs);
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
                boolean ice = z.origin == Zone.Kind.ICEBERG;
                if ((ice && !s.enableIcebergs) || (!ice && !s.enableStops)) continue; // hidden zones are not clickable
                if (t >= z.startTimeNs - tol && t <= z.effectiveEndNs(now) + tol
                        && lvl >= z.lowLevel - 0.5 && lvl <= z.highLevel + 0.5) return z;
            }
            return null;
        }

        private boolean nearRightEdge(Zone z, CanvasMouseEvent e) {
            long now = provider.getCurrentTime();
            return Math.abs(dataX(e) - z.effectiveEndNs(now)) <= timeWidth * 0.012;
        }

        /**
         * Bookmap hands press/drag events to the module that gained focus. Like Bookmap's own mouse demo we ask for
         * focus on HOVER (no button) and on right click while the pointer is over a zone, and we ask for drag events
         * only while an edge is really being dragged, so the chart can still be dragged from inside a zone.
         */
        @Override
        public int getEventScore(CanvasMouseEvent e) {
            if (dragging != null) return MouseModuleScore.GRAPH_LAYERS_MODULES_MAX.score + 1;
            if (timeWidth <= 0) return MouseModuleScore.NONE.score;
            MouseEvent me = e.sourceEvent;
            boolean hover = me.getID() != MouseEvent.MOUSE_DRAGGED && me.getClickCount() == 0;
            boolean menu = SwingUtilities.isRightMouseButton(me);
            if (!(hover || menu)) return MouseModuleScore.NONE.score;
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
