"""Message classes for camera_unit_feature_config.protobuf, built from the schema the camera unit SDK
embeds (com.oplus.camera.unit.sdk.jar, class com.oplus.ocs.camera.configure.ProtobufFeatureConfig),
saved here as camera_unit_feature_config.desc (a serialized FileDescriptorProto)."""
from pathlib import Path
from google.protobuf import descriptor_pb2, descriptor_pool, message_factory

_fd = descriptor_pb2.FileDescriptorProto()
_fd.ParseFromString((Path(__file__).with_name("camera_unit_feature_config.desc")).read_bytes())
_pool = descriptor_pool.DescriptorPool()
_pool.Add(_fd)
FeatureTable = message_factory.GetMessageClass(_pool.FindMessageTypeByName("FeatureTable"))
Feature = message_factory.GetMessageClass(_pool.FindMessageTypeByName("Feature"))


def load(data: bytes):
    t = FeatureTable()
    t.ParseFromString(data)
    return t


def dump_mode(t, mode: str) -> dict:
    """{camera type name: [(name, key, range, default, entry, type, group_conflict, n_conflicts)]}"""
    s = t.str_pool
    out = {}
    m = t.camera_feature_table.mode_feature_tables[mode]
    for ct in sorted(m.camera_type_feature_tables):
        out[s[ct]] = [(s[f.feature_name_index], s[f.feature_key_name_index], s[f.feature_value_range_index],
                       s[f.feature_default_Value_index], s[f.entry_type_index], s[f.feature_value_type_index],
                       f.group_conflict, len(f.conflict_map)) for f in m.camera_type_feature_tables[ct].feature_list]
    return out
