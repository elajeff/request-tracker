import copy
import datetime as dt
import unittest
from unittest.mock import Mock, patch

import controller as c


class ControllerTests(unittest.TestCase):
    def body(self, uid="1"):
        return {"metadata": {"name": "demo", "namespace": "preview-lab", "uid": uid, "generation": 1}}

    def test_names_separate_recreated_previews(self):
        self.assertNotEqual(c.names(self.body("1")), c.names(self.body("2")))
        self.assertLessEqual(len(c.names(self.body()) + "-credentials"), 63)

    def test_defaults_do_not_cause_repeated_updates(self):
        body = self.body()
        desired = {"apiVersion": "v1", "kind": "Service", "metadata": c.metadata(body, "demo"), "spec": {"ports": [{"port": 8080}]}}
        live = copy.deepcopy(desired)
        live["metadata"]["resourceVersion"] = "4"
        live["spec"]["clusterIP"] = "10.0.0.1"
        live["spec"]["ports"][0]["protocol"] = "TCP"
        endpoint = Mock()
        with patch.object(c, "read", return_value=live), patch.object(c, "resource", return_value=endpoint):
            c.ensure(body, desired)
            c.ensure(body, desired)
        endpoint.patch.assert_not_called()
        endpoint.create.assert_not_called()

    def test_foreign_resource_is_never_patched(self):
        desired = {"apiVersion": "v1", "kind": "Service", "metadata": c.metadata(self.body(), "demo")}
        foreign = copy.deepcopy(desired)
        foreign["metadata"]["labels"][c.OWNER] = "another-uid"
        endpoint = Mock()
        with patch.object(c, "read", return_value=foreign), patch.object(c, "resource", return_value=endpoint):
            with self.assertRaises(c.Blocked):
                c.ensure(self.body(), desired)
        endpoint.patch.assert_not_called()
        endpoint.create.assert_not_called()

    def test_retained_storage_has_no_gc_owner(self):
        value = {"metadata": c.metadata(self.body(), "data", retained=True)}
        self.assertTrue(c.owned(value, "1", retained=True))
        self.assertFalse(c.owned(value, "2", retained=True))
        self.assertNotIn("ownerReferences", value["metadata"])

    def test_condition_preserves_transition_time_on_reason_change(self):
        body = self.body()
        first = c.conditions(body, False, "Progressing", "starting")
        body["status"] = {"conditions": first}
        second = c.conditions(body, False, "ImagePullBackOff", "check image")
        self.assertEqual(first[0]["lastTransitionTime"], second[0]["lastTransitionTime"])
        self.assertEqual(second[0]["reason"], "ImagePullBackOff")

    def test_drift_changes_are_detected(self):
        self.assertFalse(c.contains({"replicas": 2}, {"replicas": 1}))
        self.assertTrue(c.contains({}, {"env": []}))
        self.assertFalse(c.contains({"env": [{"name": "FOREIGN"}]}, {"env": []}))

    def test_nginx_config_change_only_updates_frontend(self):
        body = self.body()
        body["spec"] = {"backendImage": "backend:1", "frontendImage": "frontend:1"}
        before = c.deployments(body)
        with patch.object(c, "nginx_config", return_value="server {}"):
            after = c.deployments(body)

        self.assertEqual(before[:2], after[:2])
        self.assertNotEqual(before[2]["spec"]["template"], after[2]["spec"]["template"])

    def test_lost_credentials_are_not_regenerated_for_existing_storage(self):
        body = self.body()
        body["metadata"]["creationTimestamp"] = dt.datetime.now(dt.timezone.utc).isoformat()
        body["spec"] = {"ttlSeconds": 3600, "storageRetentionPolicy": "Retain"}
        pvc = {"metadata": c.metadata(body, "data", retained=True)}
        with patch.object(c, "read", side_effect=[pvc, None]), patch.object(c, "ensure") as ensure, patch.object(c, "status") as status:
            c.reconcile(body)
        ensure.assert_not_called()
        self.assertEqual(status.call_args.args[2], "CredentialsMissing")

    def test_status_uses_the_status_subresource(self):
        body = self.body()
        body["metadata"]["resourceVersion"] = "12"
        endpoint = Mock()
        with patch.object(c, "resource", return_value=endpoint):
            c.status(body, False, "Progressing", "waiting", dt.datetime.now(dt.timezone.utc))
        endpoint.status.patch.assert_called_once()
        endpoint.patch.assert_not_called()

    def test_concurrent_secret_creation_cannot_rotate_credentials(self):
        body = self.body()
        body["metadata"].update(creationTimestamp=dt.datetime.now(dt.timezone.utc).isoformat(), resourceVersion="1")
        body["spec"] = {"ttlSeconds": 3600, "storageRetentionPolicy": "Retain"}
        endpoint = Mock()
        endpoint.create.side_effect = c.ApiException(status=409)
        with patch.object(c, "read", side_effect=[None, None]), patch.object(c, "resource", return_value=endpoint), patch.object(c, "status"):
            with self.assertRaises(c.kopf.TemporaryError):
                c.reconcile(body)
        endpoint.patch.assert_not_called()

    def test_expired_deadline_is_not_reset_on_reconcile_or_restart(self):
        body = self.body()
        body["metadata"]["creationTimestamp"] = (dt.datetime.now(dt.timezone.utc) - dt.timedelta(seconds=90)).isoformat()
        body["spec"] = {"ttlSeconds": 60}
        endpoint = Mock()
        with patch.object(c, "resource", return_value=endpoint), patch.object(c, "ensure") as ensure:
            c.reconcile(copy.deepcopy(body))
            c.reconcile(copy.deepcopy(body))
        self.assertEqual(endpoint.delete.call_count, 2)
        self.assertEqual(endpoint.delete.call_args.kwargs["body"]["preconditions"]["uid"], "1")
        ensure.assert_not_called()

    def test_secret_api_errors_are_sanitized_before_status_and_retry(self):
        body = self.body()
        body["metadata"]["creationTimestamp"] = dt.datetime.now(dt.timezone.utc).isoformat()
        body["spec"] = {"ttlSeconds": 3600, "storageRetentionPolicy": "Retain"}
        with patch.object(c, "read", side_effect=c.ApiException(status=500, reason="credential-canary", http_resp=None)), patch.object(c, "status") as status:
            with self.assertRaises(c.kopf.TemporaryError) as error:
                c.reconcile(body)
        self.assertNotIn("credential-canary", str(error.exception))
        self.assertNotIn("credential-canary", str(status.call_args))

    def test_cleanup_retries_without_deleting_a_replaced_foreign_object(self):
        body = self.body()
        body["spec"] = {"storageRetentionPolicy": "Delete"}
        foreign = {"metadata": {"name": "foreign", "uid": "new-uid"}}
        endpoint = Mock()
        with patch.object(c, "read", return_value=foreign), patch.object(c, "resource", return_value=endpoint):
            c.cleanup(body)
            c.cleanup(body)
        endpoint.delete.assert_not_called()

    def test_cleanup_read_errors_do_not_expose_api_bodies(self):
        body = self.body()
        body["spec"] = {"storageRetentionPolicy": "Retain"}
        with patch.object(c, "read", side_effect=c.ApiException(status=500, reason="credential-canary")):
            with self.assertRaises(c.kopf.TemporaryError) as error:
                c.cleanup(body)
        self.assertNotIn("credential-canary", str(error.exception))

    def test_expiry_api_errors_are_sanitized(self):
        with patch.object(c, "reconcile", side_effect=c.ApiException(status=500, reason="credential-canary")):
            with self.assertRaises(c.kopf.TemporaryError) as error:
                c.sync(self.body())
        self.assertNotIn("credential-canary", str(error.exception))

    def test_missing_deployment_is_still_progressing(self):
        items = [{"metadata": {"name": "demo-backend"}}]
        with patch.object(c, "read", return_value=None):
            with self.assertRaises(c.Blocked) as error:
                c.require_rolled_out(self.body(), items)
        self.assertEqual("Progressing", error.exception.reason)
        self.assertIn("demo-backend", error.exception.message)

    def test_any_container_waiting_error_is_reported(self):
        items = [{"metadata": {"name": "demo-backend"}}]
        live = {"metadata": {"generation": 1}, "status": {}}

        def pod(reason):
            return {"metadata": {"name": "demo-backend-1"},
                    "status": {"containerStatuses": [{"state": {"waiting": {"reason": reason}}}]}}

        endpoint = Mock()
        with patch.object(c, "read", return_value=live), patch.object(c, "resource", return_value=endpoint):
            endpoint.get.return_value.to_dict.return_value = {"items": [pod("CreateContainerConfigError")]}
            with self.assertRaises(c.Blocked) as error:
                c.require_rolled_out(self.body(), items)
            self.assertEqual("CreateContainerConfigError", error.exception.reason)
            endpoint.get.return_value.to_dict.return_value = {"items": [pod("ContainerCreating")]}
            with self.assertRaises(c.Blocked) as error:
                c.require_rolled_out(self.body(), items)
            self.assertEqual("Progressing", error.exception.reason)

    def test_pods_of_an_old_revision_do_not_count_as_ready(self):
        items = [{"metadata": {"name": "demo-backend"}}]
        ready = {"observedGeneration": 2, "updatedReplicas": 1, "availableReplicas": 1}
        live = {"metadata": {"generation": 2}, "status": ready}
        endpoint = Mock()
        endpoint.get.return_value.to_dict.return_value = {"items": []}
        with patch.object(c, "read", return_value=live), patch.object(c, "resource", return_value=endpoint):
            c.require_rolled_out(self.body(), items)
            for field, value in [("observedGeneration", 1), ("updatedReplicas", 0), ("availableReplicas", 0)]:
                live["status"] = {**ready, field: value}
                with self.subTest(field), self.assertRaises(c.Blocked):
                    c.require_rolled_out(self.body(), items)

    def test_preview_pods_reach_only_each_other_and_dns(self):
        policy = next(x for x in c.supporting_objects(self.body()) if x["kind"] == "NetworkPolicy")["spec"]
        own_pods = {"podSelector": {"matchLabels": {c.OWNER: "1"}}}
        self.assertEqual(["Ingress", "Egress"], policy["policyTypes"])
        self.assertEqual([{"from": [own_pods]}], policy["ingress"])
        peers, dns = policy["egress"]
        self.assertEqual({"to": [own_pods]}, peers)
        self.assertEqual({"k8s-app": "kube-dns"}, dns["to"][0]["podSelector"]["matchLabels"])
        self.assertEqual([53, 53], [x["port"] for x in dns["ports"]])

    def test_other_namespaces_and_deleted_previews_are_not_reconciled(self):
        now = dt.datetime.now(dt.timezone.utc).isoformat()
        for change in [{"namespace": "default"}, {"deletionTimestamp": now}]:
            body = self.body()
            body["metadata"].update(creationTimestamp=now, **change)
            body["spec"] = {"ttlSeconds": 3600, "storageRetentionPolicy": "Retain"}
            with self.subTest(change), patch.object(c, "read", return_value=None) as read, patch.object(c, "resource"), patch.object(c, "status"):
                c.reconcile(body)
                read.assert_not_called()

    def test_incomplete_credentials_are_reported(self):
        body = self.body()
        secret = {"metadata": c.metadata(body, "credentials", retained=True), "data": {"username": "cHJldmlldw=="}}
        with patch.object(c, "read", side_effect=[None, secret]):
            with self.assertRaises(c.Blocked) as error:
                c.ensure_credentials(body, retain=True)
        self.assertEqual("InvalidCredentials", error.exception.reason)

    def test_cleanup_stops_the_pods_before_deleting_storage(self):
        body = self.body()
        body["spec"] = {"storageRetentionPolicy": "Delete"}
        prefix = c.names(body)
        live = {"Deployment", "PersistentVolumeClaim", "Secret"}
        endpoint = Mock()

        def read(version, kind, namespace, name):
            return {"metadata": {**c.metadata(body, name), "uid": "live"}} if kind in live else None

        def deleted():
            return [call.kwargs["name"].removeprefix(prefix) for call in endpoint.delete.call_args_list]

        with patch.object(c, "read", side_effect=read), patch.object(c, "resource", return_value=endpoint):
            with self.assertRaises(c.kopf.TemporaryError):
                c.cleanup(body)
            self.assertEqual(["-frontend", "-backend", "-db"], deleted())

            live.remove("Deployment")
            endpoint.reset_mock()
            with self.assertRaises(c.kopf.TemporaryError):
                c.cleanup(body)
            self.assertEqual(["-data", "-credentials"], deleted())


if __name__ == "__main__":
    unittest.main()
