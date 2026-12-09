package velox.api.layer1.addons.zones;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import com.bookmap.addons.broadcasting.api.view.BroadcasterConsumer;
import com.bookmap.addons.broadcasting.api.view.listeners.ConnectionStatusListener;
import com.bookmap.addons.broadcasting.api.view.listeners.LiveEventListener;
import com.bookmap.addons.broadcasting.api.view.listeners.ProviderStatusListener;
import com.bookmap.addons.broadcasting.implementations.base.CastUtilities;
import com.bookmap.addons.broadcasting.implementations.view.BroadcastFactory;

import velox.api.layer1.Layer1ApiProvider;
import velox.api.layer1.common.Log;
import velox.indicators.sionchart.broadcasting.EventInterface;
import velox.indicators.sionchart.broadcasting.implementations.EventType;
import velox.indicators.sionchart.broadcasting.implementations.IcebergEvent;
import velox.indicators.sionchart.broadcasting.implementations.StopEvent;

/**
 * Consumes the live stop/iceberg events of Bookmap's "Stops&Icebergs On-Chart" add-on through the public
 * Broadcasting API (BrAPI). That add-on has to be enabled for the same instrument.
 *
 * Usage (same lifecycle as Bookmap's "Simple Demo Consumer"): construct in the add-on constructor,
 * {@link #start()} after UserMessageLayersChainCreatedTargeted, {@link #addAlias(String)} per instrument,
 * {@link #finish()} in finish().
 */
final class SitEventSource {
    static final String PROVIDER_NAME = "velox.indicators.sionchart.SitIndicator";

    /** Which iceberg event types count as "iceberg events". Adjust here if you want other types. */
    private static boolean countsAsIceberg(EventType t) {
        return t == EventType.DETECTION || t == EventType.EXECUTION;
    }

    interface Sink {
        /** @param rawSize size exactly as sent by the provider (divide by the instrument's size multiplier for contracts) */
        void onEvent(String alias, Zone.Kind kind, int priceLevel, int rawSize, boolean bid, long timeNs, String dedupKey);
    }

    private final BroadcasterConsumer broadcaster;
    private final Sink sink;
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final Set<String> aliases = ConcurrentHashMap.newKeySet();
    private final Set<String> subscribed = ConcurrentHashMap.newKeySet();
    private final Set<String> loggedUnknownClasses = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean firstEventLogged = new AtomicBoolean(false);

    SitEventSource(Layer1ApiProvider provider, String addonName, Class<?> ownerClass, Sink sink) {
        this.sink = sink;
        this.broadcaster = BroadcastFactory.getBroadcasterConsumer(provider, addonName, ownerClass);
        this.broadcaster.setProviderStatusListener(new ProviderStatusListener() {
            @Override
            public void providerBecameAvailable(String providerName, String providerId) {
                if (PROVIDER_NAME.equals(providerName)) connect();
            }

            @Override
            public void providerBecameUnavailable(String providerName, String providerId) {
                if (PROVIDER_NAME.equals(providerName)) {
                    connected.set(false);
                    subscribed.clear();
                }
            }
        });
        connect();
    }

    boolean isConnected() { return connected.get(); }

    /** Call after the layer chain was created (as in Bookmap's demo consumer). */
    void start() {
        if (started.compareAndSet(false, true)) broadcaster.start();
    }

    void addAlias(String alias) {
        aliases.add(alias);
        subscribe(alias);
    }

    void finish() {
        try {
            broadcaster.finish();
        } catch (RuntimeException e) {
            Log.info("ZonesAddon: BrAPI finish failed: " + e);
        }
        connected.set(false);
        subscribed.clear();
        started.set(false);
    }

    private void connect() {
        broadcaster.connectToProvider(PROVIDER_NAME, new ConnectionStatusListener() {
            @Override
            public void reactToStatusChanges(boolean status) {
                boolean old = connected.getAndSet(status);
                Log.info("ZonesAddon: BrAPI connection to Stops&Icebergs On-Chart = " + status);
                if (!status) {
                    subscribed.clear();
                } else if (!old) {
                    for (String a : aliases) subscribe(a);
                }
            }
        });
    }

    private void subscribe(String alias) {
        if (!connected.get() || !subscribed.add(alias)) return;
        Log.info("ZonesAddon: subscribing to live events of " + alias);
        broadcaster.subscribeToLiveData(PROVIDER_NAME, alias, new LiveEventListener() {
            @Override
            public void giveEvent(Object o) {
                handle(alias, o);
            }
        }, null);
    }

    private void handle(String alias, Object o) {
        try {
            String cn = o.getClass().getName();
            if (firstEventLogged.compareAndSet(false, true)) {
                Log.info("ZonesAddon: first broadcast event received, class=" + cn);
            }
            EventInterface ev;
            Zone.Kind kind;
            if (IcebergEvent.class.getName().equals(cn)) {
                ev = CastUtilities.castObject(o, IcebergEvent.class);
                if (!countsAsIceberg(ev.getType())) return;
                kind = Zone.Kind.ICEBERG;
            } else if (StopEvent.class.getName().equals(cn)) {
                ev = CastUtilities.castObject(o, StopEvent.class);
                kind = Zone.Kind.STOP;
            } else {
                if (loggedUnknownClasses.add(cn)) Log.info("ZonesAddon: ignoring unknown broadcast event class " + cn);
                return;
            }
            String key = kind + "|" + ev.getType() + "|" + ev.getOrderId() + "|" + ev.getTime() + "|" + ev.getPrice()
                    + "|" + ev.getSize() + "|" + ev.isBid();
            sink.onEvent(alias, kind, ev.getPrice(), ev.getSize(), ev.isBid(), ev.getTime(), key);
        } catch (Exception e) {
            Log.info("ZonesAddon: could not read broadcast event: " + e);
        }
    }
}
