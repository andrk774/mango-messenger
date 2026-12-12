"""Validate documented examples and coverage of reviewed routing modules.

Run with Python 3, PyYAML and jsonschema. This does not call a live service or
claim that undocumented modules have been reviewed.
"""
from pathlib import Path
import json
import re
import yaml
from jsonschema import Draft202012Validator, FormatChecker, RefResolver

root = Path(__file__).resolve().parents[1]
class UniqueLoader(yaml.SafeLoader):
    pass
def mapping(loader, node, deep=False):
    result = {}
    for key, value in node.value:
        key = loader.construct_object(key, deep=deep)
        if key in result:
            raise ValueError('duplicate YAML key: '+str(key))
        result[key] = loader.construct_object(value, deep=deep)
    return result
UniqueLoader.add_constructor(yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, mapping)
doc = yaml.load((root/'docs/api/openapi.yaml').read_text(encoding='utf-8'), Loader=UniqueLoader)
def ref(pointer):
    value = doc
    for part in pointer.removeprefix('#/').split('/'):
        value = value[part.replace('~1','/').replace('~0','~')]
    return value
def walk(value):
    if isinstance(value,dict):
        if '$ref' in value:
            assert value['$ref'].startswith('#/'), 'unreviewed external schema reference'
            ref(value['$ref'])
        for item in value.values(): walk(item)
    elif isinstance(value,list):
        for item in value: walk(item)
walk(doc)
methods = {'get','post','put','patch','delete','head','options'}
operations = {(method,path):op for path,item in doc['paths'].items() for method,op in item.items() if method in methods}
examples = 0
for (method,path),op in operations.items():
    body=op.get('requestBody',{}).get('content',{})
    if 'requestBody' in op:
        assert any('example' in media or 'examples' in media for media in body.values()), (method,path,'missing example')
    media_list=list(body.values())
    if 'x-source' in op:
        for source in op['x-source'].split('; '): assert (root/source).is_file(),source
        for response in op['responses'].values():
            if '$ref' in response: response=ref(response['$ref'])
            media_list.extend(response.get('content',{}).values())
    for media in media_list:
        values=([media['example']] if 'example' in media else [])+[item['value'] for item in media.get('examples',{}).values() if 'value' in item]
        for value in values:
            Draft202012Validator(media['schema'],resolver=RefResolver.from_schema(doc),format_checker=FormatChecker()).validate(value)
            examples+=1

base=root/'backend/app/src/main/kotlin/com/mango/backend/app'
expected=set()
for name in ['AdminRoutes.kt','CallRoutes.kt','CallSettings.kt','BackupRoutes.kt']:
    source=(base/name).read_text(encoding='utf-8')
    for method,path in re.findall(r'\b(get|post|put|patch|delete)\("(/[^"\n]+)"\)',source):
        if name=='AdminRoutes.kt' and not path.startswith('/v1/'):
            path='/v1/admin'+path
        expected.add((method,path))
automation=root/'backend/tasks/src/main/kotlin/com/mango/backend/tasks/AutomationRoutes.kt'
expected.update(re.findall(r'\b(get|post|put|patch|delete)\("(/[^"\n]+)"\)', automation.read_text(encoding='utf-8')))
kanban = root/'backend/tasks/src/main/kotlin/com/mango/backend/tasks/KanbanRoutes.kt'
kanban_routes = kanban.read_text(encoding='utf-8').split('fun Route.kanbanRoutes', 1)[1]
prefixes = re.findall(r'\broute\("([^"]+)"\)', kanban_routes)
assert prefixes == ['/v1/boards'], 'review Kanban nesting before updating route coverage'
for method, suffix in re.findall(r'\b(get|post|put|patch|delete)(?:\("([^"]*)"\))?\s*\{', kanban_routes):
    expected.add((method, prefixes[0] + suffix))
for prefix in ['/v1/support','/v1/admin/support']:
    expected|={('get',prefix),('get',prefix+'/{id}'),('post',prefix+'/{id}/reply')}
expected|={('post','/v1/support'),('post','/v1/admin/support/{id}/status')}
missing=sorted(expected-operations.keys())
assert not missing, ('reviewed routes missing',missing)
print(json.dumps({'operations':len(operations),'validated_examples':examples,'reviewed_routing_operations':len(expected),'missing_reviewed_routes':missing}))
