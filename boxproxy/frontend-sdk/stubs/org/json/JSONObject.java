package org.json;

public class JSONObject {
    public JSONObject() {}
    public JSONObject(String json) throws JSONException {}
    public JSONObject put(String name, Object value) throws JSONException { return this; }
    public JSONObject put(String name, int value) throws JSONException { return this; }
    public String optString(String name, String fallback) { return fallback; }
    public boolean optBoolean(String name, boolean fallback) { return fallback; }
    public int optInt(String name, int fallback) { return fallback; }
    public long optLong(String name, long fallback) { return fallback; }
    public JSONObject optJSONObject(String name) { return null; }
    public JSONArray optJSONArray(String name) { return null; }
    public boolean isNull(String name) { return true; }
}
