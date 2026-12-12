"""In-memory CPython runner with a deny-by-default Python network API guard.

The guard blocks common Python networking modules and entry points. It is
defense in depth, not an OS-level sandbox: native code or undocumented APIs
may bypass Python-level restrictions. The Android service process is killed
by the host if execution exceeds its deadline.
"""
import builtins
import importlib.abc
import io
import sys
import traceback

_BLOCKED_ROOTS = {
    "socket", "ssl", "urllib", "http", "requests", "httpx", "aiohttp",
    "ftplib", "smtplib", "telnetlib", "webbrowser", "subprocess", "ctypes",
}

_real_import = builtins.__import__


def _guarded_import(name, globals=None, locals=None, fromlist=(), level=0):
    root = name.split(".", 1)[0]
    if root in _BLOCKED_ROOTS:
        raise ImportError("Accès réseau/système interdit dans python_sandbox: " + root)
    return _real_import(name, globals, locals, fromlist, level)


class _NetworkImportBlocker(importlib.abc.MetaPathFinder):
    def find_spec(self, fullname, path=None, target=None):
        if fullname.split(".", 1)[0] in _BLOCKED_ROOTS:
            raise ImportError("Module interdit dans python_sandbox: " + fullname)
        return None


if not getattr(builtins, "_laya_sandbox_guard_installed", False):
    builtins.__import__ = _guarded_import
    builtins._laya_sandbox_guard_installed = True
    sys.meta_path.insert(0, _NetworkImportBlocker())


def execute(source, output_limit=4000):
    output_limit = max(0, min(int(output_limit), 4000))
    stdout = io.StringIO()
    stderr = io.StringIO()
    previous_stdout, previous_stderr = sys.stdout, sys.stderr
    namespace = {"__name__": "__main__"}
    try:
        sys.stdout, sys.stderr = stdout, stderr
        exec(compile(source, "<laya-python>", "exec"), namespace, namespace)
    except BaseException:
        traceback.print_exc(file=stderr)
    finally:
        sys.stdout, sys.stderr = previous_stdout, previous_stderr
    result = stdout.getvalue()
    error = stderr.getvalue()
    combined = result + (("\n" if result and error else "") + error)
    if len(combined) > output_limit:
        combined = combined[:output_limit] + "\n… sortie tronquée"
    return combined
