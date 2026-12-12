import unittest

from laya_sandbox import execute


class PythonSandboxPolicyTest(unittest.TestCase):
    def test_executes_in_memory_and_captures_stdout(self):
        self.assertEqual(execute("print(6 * 7)").strip(), "42")

    def test_blocks_socket_import(self):
        output = execute("import socket")
        self.assertIn("Accès réseau/système interdit", output)

    def test_blocks_url_and_java_network_imports(self):
        self.assertIn("Accès réseau/système interdit", execute("import urllib.request"))
        self.assertIn("Accès réseau/système interdit", execute("from java.net import Socket"))

    def test_blocks_os_process_launch(self):
        output = execute("import os; os.system('true')")
        self.assertIn("Opération système/réseau interdite", output)

    def test_truncates_output(self):
        output = execute("print('x' * 6000)")
        self.assertIn("sortie tronquée", output)
        self.assertLessEqual(len(output), 4000)


if __name__ == "__main__":
    unittest.main()
