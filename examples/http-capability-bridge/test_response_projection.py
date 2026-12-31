"""Offline checks for the response allowlist and traversal budget."""
import unittest
from copy import deepcopy

from response_projection import project_tree


class TreeProjectionTest(unittest.TestCase):
    def setUp(self):
        self.policy = {'fields': ['code', 'name', 'rate', 'count', 'total'],
                       'children': 'children', 'maxDepth': 3, 'maxNodes': 500}

    def test_only_selected_scalars_and_the_designated_list_are_copied(self):
        value = [{
            'code': 'A', 'name': '甲', 'count': 0, 'rate': 0.5, 'total': None,
            'private': 'omit', 'other': [{'name': 'omit'}],
            'children': [
                {'name': '乙', 'hidden': {'count': 1}, 'children': [{'name': '丙', 'children': []}]},
                {'code': False, 'children': None}, {},
            ],
        }]
        original = deepcopy(value)
        projected = project_tree(value, self.policy)
        self.assertEqual([{
            'code': 'A', 'name': '甲', 'count': 0, 'rate': 0.5, 'total': None,
            'children': [
                {'name': '乙', 'children': [{'name': '丙', 'children': []}]},
                {'code': False, 'children': None}, {},
            ],
        }], projected)
        projected[0]['children'][0]['name'] = 'changed'
        self.assertEqual(original, value)

    def test_children_key_is_configurable_and_does_not_implicitly_include_other_trees(self):
        policy = dict(self.policy, children='items')
        value = [{'items': [{'code': 7}], 'children': [{'code': 8}]}]
        self.assertEqual([{'items': [{'code': 7}]}], project_tree(value, policy))
        self.assertEqual([], project_tree([], policy))

    def test_depth_counts_nonempty_levels_and_stops_cycles(self):
        leaf = [{'code': 'a', 'children': None}]
        for _ in range(2):
            leaf = [{'children': leaf}]
        self.assertEqual(leaf, project_tree(leaf, self.policy))
        with self.assertRaises(ValueError):
            project_tree([{'children': leaf}], self.policy)
        cyclic = [{}]
        cyclic[0]['children'] = cyclic
        with self.assertRaises(ValueError):
            project_tree(cyclic, self.policy)

    def test_node_budget_is_shared_by_siblings_and_roots(self):
        tree = [{'children': [{}] * 298}, {'children': [{}] * 200}]
        self.assertEqual(tree, project_tree(tree, self.policy))
        tree[1]['children'].append({})
        with self.assertRaises(ValueError):
            project_tree(tree, self.policy)
        with self.assertRaises(ValueError):
            project_tree([{}] * 501, self.policy)

    def test_rejects_non_list_roots_or_children_and_non_object_nodes(self):
        for value in (None, {}, '[]', [1], [None], [{'children': {}}], [{'children': [None]}],
                      [{'children': '[]'}], [{'children': True}]):
            with self.subTest(value=value), self.assertRaises(ValueError):
                project_tree(value, self.policy)

    def test_selected_values_must_be_bounded_finite_json_scalars(self):
        for value in ({}, [], object(), b'bytes', float('nan'), float('inf'), -float('inf'),
                      'x' * 4097, 1 << 256):
            with self.subTest(kind=type(value)), self.assertRaises(ValueError):
                project_tree([{'name': 'ok'}, {'rate': value}], self.policy)
        valid = [{'name': 'x' * 4096, 'total': (1 << 256) - 1}]
        self.assertEqual(valid, project_tree(valid, self.policy))

    def test_unsafe_duplicate_and_conflicting_policy_keys_fail_even_for_empty_input(self):
        for fields in ([], 'name', ['name', 'name'], ['name', 'Name'], ['Children'],
                       ['__proto__'], ['Constructor'], ['prototype'], ['Authorization'], ['token'],
                       ['a.b'], ['a' * 129], [None], [f'f{i}' for i in range(129)]):
            with self.subTest(fields=fields), self.assertRaises(ValueError):
                project_tree([], dict(self.policy, fields=fields))
        for children in ('name', '__class__', 'prototype', '', None):
            with self.subTest(children=children), self.assertRaises(ValueError):
                project_tree([], dict(self.policy, children=children))

    def test_policy_is_explicit_and_bounded(self):
        for policy in (None, {}, dict(self.policy, maxDepth=True), dict(self.policy, maxDepth=0),
                       dict(self.policy, maxDepth=17), dict(self.policy, maxNodes=1.0),
                       dict(self.policy, maxNodes=-1), dict(self.policy, maxNodes=10_001),
                       dict(self.policy, unknown=True)):
            with self.subTest(policy=policy), self.assertRaises(ValueError):
                project_tree([], policy)
