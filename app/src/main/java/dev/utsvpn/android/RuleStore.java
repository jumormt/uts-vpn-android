package dev.utsvpn.android;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class RuleStore {
    private final SharedPreferences prefs;

    RuleStore(Context context) {
        prefs = context.getSharedPreferences("forwards", Context.MODE_PRIVATE);
    }

    List<ForwardRule> read() {
        String data = prefs.getString("rules", null);
        if (data == null) return new ArrayList<>(ForwardRule.defaults());
        List<ForwardRule> rules = new ArrayList<>();
        try {
            JSONArray items = new JSONArray(data);
            for (int i = 0; i < items.length(); i++) {
                JSONObject obj = items.getJSONObject(i);
                ForwardRule r = new ForwardRule(obj.getString("name"), obj.getString("host"),
                        obj.getInt("local_port"), obj.getInt("remote_port"), obj.getBoolean("ssh"),
                        obj.getString("user"), obj.getInt("ssh_port"), obj.getBoolean("enabled"));
                r.validateSlot(rules, i);
                rules.add(r);
            }
            return rules;
        } catch (JSONException | IllegalArgumentException e) {
            return new ArrayList<>(); // Never start forwarding from malformed configuration.
        }
    }

    void save(List<ForwardRule> rules) {
        JSONArray items = new JSONArray();
        try {
            for (ForwardRule r : rules) {
                items.put(new JSONObject().put("name", r.name()).put("host", r.host())
                        .put("local_port", r.local()).put("remote_port", r.remote())
                        .put("ssh", r.ssh()).put("user", r.user()).put("ssh_port", r.sshPort())
                        .put("enabled", r.enabled()));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        prefs.edit().putString("rules", items.toString()).apply();
    }

    String hostKey(ForwardRule r) {
        return prefs.getString("host:" + r.endpoint(), null);
    }

    void trust(ForwardRule r, String publicKey) {
        prefs.edit().putString("host:" + r.endpoint(), publicKey).apply();
    }
}
