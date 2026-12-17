// Test script: puts a TextMeshPro label saying "success!" 2 m in front of the game camera.
// Needs a Unity IL2CPP game and the IL2CPP bridge turned on in the Scripts tab.

if (typeof Il2Cpp === "undefined") {
    console.error("[tmp-success] Il2Cpp is missing. Turn on 'Load frida-il2cpp-bridge first' and set the bridge file in Scripts.");
} else {
    // "main": Unity objects may only be created and changed on the game's main thread.
    Il2Cpp.perform(() => {
        const core = Il2Cpp.domain.assembly("UnityEngine.CoreModule").image;
        const GameObject = core.class("UnityEngine.GameObject");
        const Camera = core.class("UnityEngine.Camera");
        const Resources = core.class("UnityEngine.Resources");

        // TMP usually lives in Unity.TextMeshPro, but older games ship it inside another assembly.
        const findClass = name => {
            for (const a of Il2Cpp.domain.assemblies) {
                const c = a.image.tryClass(name);
                if (c) return c;
            }
            return null;
        };
        const TextMeshPro = findClass("TMPro.TextMeshPro");
        const TMP_FontAsset = findClass("TMPro.TMP_FontAsset");
        if (!TextMeshPro) {
            console.error("[tmp-success] This game doesn't include TextMeshPro.");
            return;
        }

        // Camera.main needs the MainCamera tag; fall back to any active camera (VR rigs vary).
        let cam = Camera.method("get_main").invoke();
        if (cam.isNull()) {
            const all = Camera.method("get_allCameras").invoke();
            if (all.length > 0) cam = all.get(0);
        }
        if (cam.isNull()) {
            console.error("[tmp-success] No camera found yet. Try Inject again once the game is in a scene.");
            return;
        }

        const go = GameObject.alloc();
        go.method(".ctor", 1).invoke(Il2Cpp.string("NFI_Success"));
        const tmp = go.method("AddComponent", 1).invoke(TextMeshPro.type.object);

        tmp.method("set_text").invoke(Il2Cpp.string("success!"));
        tmp.method("set_fontSize").invoke(2); // about 20 cm tall at 2 m
        try {
            tmp.method("set_alignment").invoke(514); // TextAlignmentOptions.Center
        } catch (e) {
            console.warn("[tmp-success] Couldn't center the text: " + e);
        }

        // A runtime TMP object only gets a font if the game ships TMP's default settings; otherwise borrow a loaded one.
        if (tmp.method("get_font").invoke().isNull() && TMP_FontAsset) {
            const fonts = Resources.method("FindObjectsOfTypeAll", 1).invoke(TMP_FontAsset.type.object);
            if (fonts.length > 0) tmp.method("set_font").invoke(fonts.get(0));
            else console.warn("[tmp-success] No TMP font is loaded, so the text may be invisible.");
        }

        // Child of the camera with no rotation, then 2 m forward: it follows your head and faces you.
        const t = go.method("get_transform").invoke();
        t.method("SetParent", 2).invoke(cam.method("get_transform").invoke(), false);
        // via localPosition: games often strip Transform.Translate when they never call it
        const pos = t.method("get_localPosition").invoke();
        pos.field("z").value = 2;
        t.method("set_localPosition").invoke(pos);

        console.log("[tmp-success] success! Label attached to " + cam.method("get_name").invoke());
    }, "main");
}
