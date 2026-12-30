package android.content.res;

import java.util.ArrayList;
import java.util.List;

public class AssetManager {
    public String owner;
    public RuntimeException lookupFailure;
    public String selectedLanguage = "en";
    public final List<Integer> lookedUpIds;

    public AssetManager(String owner) {
        this.owner = owner;
        this.lookedUpIds = new ArrayList<>();
    }

    private AssetManager(AssetManager source) {
        owner = source.owner;
        lookupFailure = source.lookupFailure;
        lookedUpIds = source.lookedUpIds;
    }

    public AssetManager isolatedConfiguration() {
        return new AssetManager(this);
    }
}
