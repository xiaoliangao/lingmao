"""Open a fixture entry point and, when it never becomes ready, name the module that failed to load.

Reports only module paths, HTTP statuses and the first error line of the local Vite log: no response bodies.
"""
import re
from urllib.parse import urlsplit

# Vite serves the fixture and every source module from these paths; its client and helpers live under /@...
MODULE_PREFIXES = ('/node_modules/', '/src/', '/@')
VITE_ERROR = re.compile(r'\[vite\].*?(?:error|Error)[^:]*:\s*(.+)')
ANSI = re.compile(r'\x1b\[[0-9;]*m')


class EntryLoadFailure(AssertionError):
    """The fixture page loaded but its entry module graph did not finish."""


def first_vite_error(artifacts):
    try:
        lines = (artifacts / 'vite.log').read_text(errors='replace').splitlines()
    except OSError:
        return None
    for line in lines:
        match = VITE_ERROR.search(ANSI.sub('', line))
        if match:
            return match.group(1).strip()[:300]
    return None


async def open_entry(page, url, ready, artifacts, timeout=60000):
    """Navigate and wait for `ready` (a JS expression); on timeout raise with the first failed module."""
    failed = []

    def record(response):
        path = urlsplit(response.url).path
        if response.status >= 400 and path.startswith(MODULE_PREFIXES) and all(item['path'] != path for item in failed):
            failed.append({'path': path, 'status': response.status})

    page.on('response', record)
    try:
        await page.goto(url)
        await page.wait_for_function(ready, timeout=timeout)
    except Exception as error:
        # Prefer a module the server could not build (500) over transient dependency reloads (504).
        first = next((item for item in failed if item['status'] == 500), failed[0] if failed else None)
        parts = [f'fixture entry not ready ({ready}) within {timeout} ms']
        parts.append(f"first failed module: {first['path']} (HTTP {first['status']})" if first else 'no module request failed')
        vite = first_vite_error(artifacts)
        if vite:
            parts.append(f'vite: {vite}')
        if len(failed) > 1:
            parts.append('also failed: ' + ', '.join(f"{item['path']} ({item['status']})" for item in failed if item is not first)[:500])
        raise EntryLoadFailure('; '.join(parts)) from error
    finally:
        page.remove_listener('response', record)
