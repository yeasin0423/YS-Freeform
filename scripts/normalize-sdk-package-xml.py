#!/usr/bin/env python3
"""Remove unused XML namespace declarations from Android SDK package.xml files.

Android Gradle Plugin 8.1.1 bundles sdklib 31.1.1, whose schema modules only
understand package.xml namespace versions up to 3. Newer sdkmanager releases
declare additional (usually unused) namespaces in the document header, for
example ``repo/common/04`` or ``sys-img2/05``, which makes AGP log:

    Warning: SDK processing. This version only understands SDK XML versions up
    to 3 but an SDK XML file of version 4 was encountered.

An ``xmlns:prefix`` declaration that is never referenced in the document has no
effect on parsing, so dropping it is safe and silences the warning without
upgrading the Gradle/AGP/Kotlin toolchain. Referenced prefixes are preserved.

Usage:
    normalize-sdk-package-xml.py <package.xml|directory> [...]
"""

import os
import re
import sys

# The root element of a package.xml is always a ``<nsN:repository ...>`` tag.
_ROOT = re.compile(r"<[A-Za-z_][\w.-]*:repository\b[^>]*>")
_DECL = re.compile(r'\sxmlns:([A-Za-z_][\w.-]*)="([^"]*)"')


def _version(uri):
    """Return the numeric schema version trailing a namespace URI, or None."""
    last = uri.rstrip("/").rsplit("/", 1)[-1]
    return int(last) if last.isdigit() else None


def normalize(path):
    """Strip unreferenced namespace declarations newer than version 3.

    Returns True when the file was modified.
    """
    with open(path, encoding="utf-8") as handle:
        text = handle.read()

    match = _ROOT.search(text)
    if not match:
        return False

    tag = match.group(0)
    body = text[: match.start()] + text[match.end() :]
    declarations = _DECL.findall(tag)

    new_tag = tag
    for prefix, uri in declarations:
        version = _version(uri)
        if version is None or version <= 3:
            continue
        # Keep the declaration if the prefix or the full URI is referenced in
        # the body, for example in an ``xsi:type="ns4:platformDetailsType"`` or
        # an ``xsi:schemaLocation`` value.
        if re.search(r"\b" + re.escape(prefix) + r":", body) or uri in body:
            continue
        new_tag = new_tag.replace(f' xmlns:{prefix}="{uri}"', "", 1)

    if new_tag == tag:
        return False

    with open(path, "w", encoding="utf-8") as handle:
        handle.write(text.replace(tag, new_tag, 1))
    return True


def _package_xml_files(path):
    if os.path.isdir(path):
        for root, _dirs, files in os.walk(path):
            if "package.xml" in files:
                yield os.path.join(root, "package.xml")
    else:
        yield path


def main(argv):
    if len(argv) < 2:
        print(
            "usage: normalize-sdk-package-xml.py <package.xml|directory> [...]",
            file=sys.stderr,
        )
        return 2

    normalized = 0
    scanned = 0
    for argument in argv[1:]:
        for path in _package_xml_files(argument):
            try:
                changed = normalize(path)
            except FileNotFoundError:
                print(f"skip (missing): {path}", file=sys.stderr)
                continue
            scanned += 1
            if changed:
                normalized += 1
                print(f"normalized: {path}")
    print(f"SDK package.xml: {normalized} normalized, {scanned - normalized} unchanged")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
