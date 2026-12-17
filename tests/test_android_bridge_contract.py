from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[1]


class AndroidBridgeContractTests(unittest.TestCase):
    def test_every_javascript_bridge_call_has_a_kotlin_method(self):
        html = (ROOT / "app/src/main/assets/index.html").read_text(encoding="utf-8")
        kotlin = (ROOT / "app/src/main/java/ai/nexus/mobile/MainActivity.kt").read_text(encoding="utf-8")
        calls = set(re.findall(r"NexusAndroid\.([A-Za-z_$][\w$]*)\s*\(", html))
        methods = set(re.findall(r"fun\s+([A-Za-z_$][\w$]*)\s*\(", kotlin))
        missing = sorted(calls - methods)
        self.assertEqual([], missing, f"HTML calls missing Kotlin bridge methods: {missing}")

    def test_background_service_controls_are_exposed(self):
        kotlin = (ROOT / "app/src/main/java/ai/nexus/mobile/MainActivity.kt").read_text(encoding="utf-8")
        for method in ("startBackgroundService", "stopBackgroundService", "isBackgroundServiceActive"):
            self.assertRegex(kotlin, rf"@JavascriptInterface\s+fun\s+{method}\s*\(")

    def test_local_and_online_modes_are_explicitly_available(self):
        html = (ROOT / "app/src/main/assets/index.html").read_text(encoding="utf-8")
        for mode in ('value="auto"', 'value="local"', 'value="online"'):
            self.assertIn(mode, html)
        self.assertIn('id="ai-client-token"', html)
        self.assertIn("NexusAndroid.requestOnlineAI(endpoint,token,query,id)", html)
        self.assertIn('setRequestProperty("x-goog-api-key", token)', kotlin)
        self.assertIn('gemini-3.5-flash-lite', html)
        self.assertIn('generateContent', kotlin)
        self.assertNotIn('gpt-4o-mini', kotlin)
        self.assertNotIn("localStorage.setItem(AI_TOKEN_KEY", html)


if __name__ == "__main__":
    unittest.main()
