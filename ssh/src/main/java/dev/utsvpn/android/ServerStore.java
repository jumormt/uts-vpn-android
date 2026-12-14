package dev.utsvpn.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** App-private server profiles. No passwords or private keys are serialized. */
final class ServerStore {
    private final SharedPreferences prefs;

    ServerStore(Context context) {
        prefs = context.getSharedPreferences("profiles", Context.MODE_PRIVATE);
    }

    List<Server> load() {
        List<Server> result = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(prefs.getString("servers", "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                Server item = new Server(o.getString("name"), o.getString("host"),
                        o.getInt("port"), o.getString("user"), o.getString("hostKey"));
                item.knownHosts();
                item.fingerprint();
                result.add(item);
            }
        } catch (JSONException | IllegalArgumentException e) {
            result.clear();
        }
        return result;
    }

    void save(List<Server> servers) {
        JSONArray array = new JSONArray();
        try {
            for (Server item : servers) {
                item.knownHosts();
                array.put(new JSONObject().put("name", item.name()).put("host", item.host())
                        .put("port", item.port()).put("user", item.user()).put("hostKey", item.hostKey()));
            }
        } catch (JSONException e) { throw new IllegalStateException(e); }
        prefs.edit().putString("servers", array.toString()).apply();
    }
}
