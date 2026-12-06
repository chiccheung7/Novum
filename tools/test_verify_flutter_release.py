"""Final-DEX contract regressions for the minified Flutter add-to-app host."""
import importlib.util
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile


SPEC = importlib.util.spec_from_file_location("flutter_release", Path(__file__).with_name("verify-flutter-release.py"))
VERIFY = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(VERIFY)


def uleb(value):
    result = bytearray()
    while value >= 128:
        result.append((value & 127) | 128)
        value >>= 7
    return result + bytes([value])


def fixture_dex(names, *, method_name="registerWith", public_static=True,
                skip_plugin=None, skip_call=None, rename_native=False, parameter=None,
                inline_constructor=False, skip_allocation=None, skip_init=None,
                wrong_argument=None, overwrite_plugin=None, unreachable_plugin=None,
                move_plugin=False):
    """Small DEX tables/bodies with independently configurable broken contracts."""
    desc = VERIFY.descriptor
    registrant = desc(names[VERIFY.REGISTRANT])
    engine = desc(names[VERIFY.ENGINE])
    registry = desc(names[VERIFY.REGISTRY])
    plugin_type = desc(names[VERIFY.PLUGIN])
    plugins = [desc(names[name]) for name in VERIFY.PLUGINS]
    protos = [((), "V"), ((parameter or engine,), "V"),
              (("J", "J", "Landroid/view/Surface;", "I", "I", "Z"), "V"),
              (("J", "I", "I"), "V"), ((plugin_type,), "V")]
    methods = [(registrant, method_name, 1)]
    methods += [(plugin, "<init>", 0) for plugin in plugins]
    methods += [(plugins[0], "renamed" if rename_native else "nativeSetSurface", 2),
                (plugins[0], "nativeSetSurfaceSize", 3)]
    methods += [(registry, "a", 4), ("Ljava/lang/Object;", "<init>", 0)]
    all_types = sorted({registrant, engine, registry, plugin_type, *plugins, "V", "I", "J", "Z",
                        "Landroid/view/Surface;", "Ljava/lang/Object;",
                        *(arg for args, _ in protos for arg in args)})
    strings = sorted({*all_types, *(name for _, name, _ in methods)})
    sidx, tidx = {s: i for i, s in enumerate(strings)}, {s: i for i, s in enumerate(all_types)}
    methods.sort(key=lambda item: (tidx[item[0]], sidx[item[1]], item[2]))
    classes = sorted({registrant, engine, registry, plugin_type, *plugins} -
                     ({plugins[skip_plugin]} if skip_plugin is not None else set()))
    str_off = 112
    type_off = str_off + 4 * len(strings)
    proto_off = type_off + 4 * len(all_types)
    method_off = proto_off + 12 * len(protos)
    class_off = method_off + 8 * len(methods)
    data_off = class_off + 32 * len(classes)
    data = bytearray(data_off)
    data[:8] = b"dex\n035\x00"
    struct.pack_into("<II", data, 36, 112, 0x12345678)
    for offset, count, start in ((56, len(strings), str_off), (64, len(all_types), type_off),
                                 (72, len(protos), proto_off), (88, len(methods), method_off),
                                 (96, len(classes), class_off)):
        struct.pack_into("<II", data, offset, count, start)
    for i, string in enumerate(strings):
        struct.pack_into("<I", data, str_off + 4 * i, len(data))
        data.extend(uleb(len(string)) + string.encode() + b"\x00")
    for i, name in enumerate(all_types):
        struct.pack_into("<I", data, type_off + 4 * i, sidx[name])
    for i, (args, result) in enumerate(protos):
        parameters = 0
        if args:
            data.extend(b"\x00" * (-len(data) % 4))
            parameters = len(data)
            data.extend(struct.pack("<I", len(args)))
            data.extend(struct.pack(f"<{len(args)}H", *(tidx[arg] for arg in args)))
        struct.pack_into("<III", data, proto_off + 12 * i, 0, tidx[result], parameters)
    codes = {}
    for i, (owner, name, proto) in enumerate(methods):
        struct.pack_into("<HHI", data, method_off + 8 * i, tidx[owner], proto, sidx[name])
        if name not in (method_name, "<init>", "a"):
            continue
        units = []
        if owner == registrant:
            for number, plugin in enumerate(plugins):
                block = []
                if number != skip_allocation:
                    block.extend((0x0022, tidx[plugin]))  # new-instance v0
                if number != skip_init:
                    constructor = "Ljava/lang/Object;" if inline_constructor else plugin
                    block.extend((0x1070, methods.index((constructor, "<init>", 0)), 0))
                if number == overwrite_plugin:
                    block.append(0x0012)  # const/4 v0, 0
                if move_plugin:
                    block.append(0x0207)  # move-object v2, v0
                if number != skip_call:
                    argument = 2 if move_plugin or number == wrong_argument else 0
                    block.extend((0x206e, methods.index((registry, "a", 4)), 1 | argument << 4))
                if number == unreachable_plugin:
                    units.append((len(block) + 1) << 8 | 0x28)
                units.extend(block)
        units.append(0x0e)
        data.extend(b"\x00" * (-len(data) % 4))
        codes[i] = len(data)
        data.extend(struct.pack("<HHHHII", 1, 0, 1, 0, 0, len(units)))
        data.extend(struct.pack(f"<{len(units)}H", *units))
    for index, owner in enumerate(classes):
        at = class_off + 32 * index
        own_methods = [(i, method) for i, method in enumerate(methods) if method[0] == owner]
        struct.pack_into("<I", data, at, tidx[owner])
        if not own_methods:
            continue
        struct.pack_into("<I", data, at + 24, len(data))
        data.extend(b"\x00\x00" + uleb(len(own_methods)) + b"\x00")
        previous = 0
        for i, (_, name, _) in own_methods:
            flags = (9 if public_static else 1) if owner == registrant else (1 if name in ("<init>", "a") else 0x108)
            data.extend(uleb(i - previous) + uleb(flags) + uleb(codes.get(i, 0)))
            previous = i
    struct.pack_into("<I", data, 32, len(data))
    return bytes(data)


class ReleaseEntryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name)
        self.apk, self.mapping = root / "test.apk", root / "mapping.txt"
        self.names = {name: (name if name == VERIFY.REGISTRANT else f"renamed.C{i}")
                      for i, name in enumerate((VERIFY.REGISTRANT, VERIFY.ENGINE, VERIFY.REGISTRY,
                                                VERIFY.PLUGIN, *VERIFY.PLUGINS))}

    def audit(self, dex_name="classes2.dex", **options):
        self.mapping.write_text("".join(f"{old} -> {new}:\n" +
                                       (f"    void add({VERIFY.PLUGIN}) -> a\n" if old == VERIFY.REGISTRY else "")
                                       for old, new in self.names.items()), encoding="utf-8")
        with zipfile.ZipFile(self.apk, "w") as archive:
            archive.writestr(dex_name, fixture_dex(self.names, **options))
        return VERIFY.audit(self.apk, self.mapping)

    def test_final_dex_entry_and_all_plugin_registration_calls_pass(self):
        result = self.audit()
        self.assertTrue(result["passed"])
        self.assertEqual(list(VERIFY.PLUGINS), result["plugins"])

    def test_inlined_empty_constructors_and_moved_object_register_pass(self):
        for options in ({"inline_constructor": True}, {"move_plugin": True},
                        {"inline_constructor": True, "move_plugin": True}):
            with self.subTest(options=options):
                self.assertTrue(self.audit(**options)["passed"])

    def test_double_digit_multidex_and_primary_dex_are_checked(self):
        for name in ("classes.dex", "classes10.dex"):
            with self.subTest(name=name):
                self.assertTrue(self.audit(dex_name=name)["passed"])

    def test_renamed_registrant_fails_even_when_mapping_and_dex_agree(self):
        self.names[VERIFY.REGISTRANT] = "renamed.Registrant"
        with self.assertRaisesRegex(ValueError, "entry class was renamed"):
            self.audit()

    def test_method_rename_nonstatic_and_wrong_parameter_fail(self):
        for options in ({"method_name": "a"}, {"public_static": False}, {"parameter": "I"}):
            with self.subTest(options=options), self.assertRaisesRegex(ValueError, "public static registerWith"):
                self.audit(**options)

    def test_allocations_and_constructors_without_registration_fail(self):
        for plugin in range(len(VERIFY.PLUGINS)):
            with self.subTest(plugin=plugin), self.assertRaisesRegex(ValueError, "does not allocate and register"):
                self.audit(skip_call=plugin)

    def test_bad_object_dataflow_or_unreachable_registration_fails(self):
        for option in ("skip_allocation", "skip_init", "wrong_argument", "overwrite_plugin", "unreachable_plugin"):
            with self.subTest(option=option), self.assertRaisesRegex(ValueError, "does not allocate and register"):
                self.audit(**{option: 0})

    def test_moved_registry_method_is_resolved_by_qualified_original_signature(self):
        registry = VERIFY.registry_add_methods(
            f"some.MergedClass -> z:\n    1:6:void {VERIFY.REGISTRY}.add({VERIFY.PLUGIN}):131:131 -> m\n",
            "LP;")
        self.assertEqual({("Lz;", "m", "(LP;)V")}, registry)

    def test_method_reference_does_not_replace_real_plugin_class(self):
        with self.assertRaisesRegex(ValueError, "plugin is absent"):
            self.audit(skip_plugin=0)

    def test_native_method_rename_fails(self):
        with self.assertRaisesRegex(ValueError, "FVP JNI entry"):
            self.audit(rename_native=True)

    def test_mapping_missing_plugin_fails(self):
        self.audit()
        self.mapping.write_text(f"{VERIFY.REGISTRANT} -> {VERIFY.REGISTRANT}:\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "mapping is missing"):
            VERIFY.audit(self.apk, self.mapping)


class DexInstructionTests(unittest.TestCase):
    def test_unsupported_dex_container_or_invalid_header_fails(self):
        names = {name: name for name in (VERIFY.REGISTRANT, VERIFY.ENGINE, VERIFY.REGISTRY,
                                         VERIFY.PLUGIN, *VERIFY.PLUGINS)}
        original = fixture_dex(names)
        for offset, value in ((0, b"dex\n041\x00"), (36, struct.pack("<I", 0)),
                              (56, struct.pack("<II", 1, len(original)))):
            data = bytearray(original)
            data[offset:offset + len(value)] = value
            with self.subTest(offset=offset), self.assertRaises(ValueError):
                VERIFY.Dex(bytes(data))

    def test_uleb_bounds_and_overflow_fail(self):
        dex = VERIFY.Dex.__new__(VERIFY.Dex)
        for data in (b"\x80", b"\xff\xff\xff\xff\x10"):
            dex.data = data
            with self.subTest(data=data), self.assertRaises(ValueError):
                dex.uleb(0)

    def test_operand_bytes_cannot_be_interpreted_as_call_opcode(self):
        self.assertEqual([(0, 0x14, 3), (3, 0x0e, 1)],
                         list(VERIFY.instructions((0x14, 0x70, 0xffff, 0x0e))))

    def test_switch_and_array_payloads_are_skipped_as_data(self):
        for payload in ((0x100, 1, 0, 0, 0x70, 0),
                        (0x200, 1, 0, 0, 0x70, 0),
                        (0x300, 1, 2, 0, 0x70)):
            with self.subTest(payload=payload):
                result = list(VERIFY.instructions((*payload, 0x0e)))
                self.assertEqual([(0, 0, len(payload)), (len(payload), 0x0e, 1)], result)

    def test_malformed_instruction_or_payload_fails_closed(self):
        for units in ((0x70,), (0x300,), (0x300, 2, 4, 0), (0x300, 0, 0, 0), (0x400, 0), (0x3e,)):
            with self.subTest(units=units), self.assertRaises(ValueError):
                list(VERIFY.instructions(units))


if __name__ == "__main__":
    unittest.main()
