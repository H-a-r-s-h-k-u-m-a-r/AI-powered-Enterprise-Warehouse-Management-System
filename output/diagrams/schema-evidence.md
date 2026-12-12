# V79 schema evidence

Catalog metadata collected with a read-only PostgreSQL session.

302 visible base tables, 5182 catalog constraints and 860 indexes.
Counts include migration history and partition-level metadata.

## Tables by schema

- ai 12
- audit 3
- automation 13
- config 7
- event 7
- facility 3
- iam 8
- inbound 15
- integration 9
- inventory 33
- knowledge 5
- loading 8
- master 15
- monitoring 6
- outbound 19
- packing 15
- picking 5
- prediction 15
- putaway 7
- quality 2
- recovery 11
- replenishment 2
- scheduler 8
- shipping 10
- support 11
- task 7
- tenant 2
- transport 2
- warehouseos_meta 1
- wave 23
- workbench 12
- yard 6

## erd-scope

A line joins a dependent table to its referenced table. Some connections go through bridge tables outside this view.

- facility.location_master / location_warehouse_zone_fk / FOREIGN KEY (warehouse_id, zone_id) REFERENCES facility.warehouse_zone(warehouse_id, id) ON DELETE RESTRICT
- facility.warehouse_master / warehouse_company_fk / FOREIGN KEY (company_id) REFERENCES tenant.company_master(id) ON DELETE RESTRICT
- facility.warehouse_zone / zone_warehouse_fk / FOREIGN KEY (warehouse_id) REFERENCES facility.warehouse_master(id) ON DELETE RESTRICT
- iam.user_role / user_role_role_id_scope_fkey / FOREIGN KEY (role_id, scope) REFERENCES iam.role_master(id, scope)
- iam.user_role / user_role_user_id_fkey / FOREIGN KEY (user_id) REFERENCES iam.user_profile(id) ON DELETE CASCADE
- iam.user_role / user_role_user_id_tenant_id_fkey / FOREIGN KEY (user_id, tenant_id) REFERENCES iam.user_tenant(user_id, tenant_id)
- iam.user_role / user_role_user_id_tenant_id_warehouse_id_fkey / FOREIGN KEY (user_id, tenant_id, warehouse_id) REFERENCES iam.user_warehouse(user_id, tenant_id, warehouse_id)
- master.item_master / item_master_tenant_id_category_id_fkey / FOREIGN KEY (tenant_id, category_id) REFERENCES master.item_category(tenant_id, id)
- master.item_master / item_master_tenant_id_fkey / FOREIGN KEY (tenant_id) REFERENCES tenant.tenant_master(id)
- tenant.company_master / company_tenant_fk / FOREIGN KEY (tenant_id) REFERENCES tenant.tenant_master(id) ON DELETE RESTRICT

Selected index definitions

- CREATE UNIQUE INDEX location_code_per_warehouse ON facility.location_master USING btree (warehouse_id, code)
- CREATE UNIQUE INDEX location_master_pkey ON facility.location_master USING btree (id)
- CREATE INDEX location_zone_catalog_idx ON facility.location_master USING btree (warehouse_id, zone_id, code)
- CREATE UNIQUE INDEX warehouse_location_identity ON facility.location_master USING btree (warehouse_id, id)
- CREATE UNIQUE INDEX warehouse_code_per_company ON facility.warehouse_master USING btree (company_id, code)
- CREATE UNIQUE INDEX warehouse_id_company_unique ON facility.warehouse_master USING btree (id, company_id)
- CREATE UNIQUE INDEX warehouse_master_pkey ON facility.warehouse_master USING btree (id)
- CREATE UNIQUE INDEX warehouse_zone_pkey ON facility.warehouse_zone USING btree (id)
- CREATE UNIQUE INDEX zone_code_per_warehouse ON facility.warehouse_zone USING btree (warehouse_id, code)
- CREATE UNIQUE INDEX zone_warehouse_identity ON facility.warehouse_zone USING btree (warehouse_id, id)
- CREATE UNIQUE INDEX role_master_code_key ON iam.role_master USING btree (code)
- CREATE UNIQUE INDEX role_master_id_scope_key ON iam.role_master USING btree (id, scope)
- CREATE UNIQUE INDEX role_master_pkey ON iam.role_master USING btree (id)
- CREATE UNIQUE INDEX user_profile_id_kind_key ON iam.user_profile USING btree (id, kind)
- CREATE UNIQUE INDEX user_profile_issuer_subject_key ON iam.user_profile USING btree (issuer, subject)

## erd-stock

A line joins a dependent table to its referenced table. Some connections go through bridge tables outside this view.

- facility.location_master / location_warehouse_zone_fk / FOREIGN KEY (warehouse_id, zone_id) REFERENCES facility.warehouse_zone(warehouse_id, id) ON DELETE RESTRICT
- inbound.asn / asn_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- inbound.asn / asn_tenant_id_warehouse_id_purchase_order_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id) REFERENCES inbound.purchase_order(tenant_id, warehouse_id, id)
- inbound.asn_line / asn_line_tenant_id_warehouse_id_asn_id_carton_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, asn_id, carton_id) REFERENCES inbound.asn_carton(tenant_id, warehouse_id, asn_id, id)
- inbound.asn_line / asn_line_tenant_id_warehouse_id_asn_id_pallet_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, asn_id, pallet_id) REFERENCES inbound.asn_pallet(tenant_id, warehouse_id, asn_id, id)
- inbound.asn_line / asn_line_tenant_id_warehouse_id_purchase_order_id_asn_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id, asn_id) REFERENCES inbound.asn(tenant_id, warehouse_id, purchase_order_id, id)
- inbound.asn_line / asn_line_tenant_id_warehouse_id_purchase_order_id_purchase_fkey / FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id, purchase_order_line_id, item_id) REFERENCES inbound.purchase_order_line(tenant_id, warehouse_id, purchase_order_id, id, item_id)
- inbound.purchase_order / purchase_order_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- inbound.purchase_order / purchase_order_tenant_id_supplier_id_fkey / FOREIGN KEY (tenant_id, supplier_id) REFERENCES master.supplier_master(tenant_id, id)
- inbound.purchase_order / purchase_order_tenant_id_warehouse_id_fkey / FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
- inbound.purchase_order_line / purchase_order_line_tenant_id_item_id_fkey / FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id)
- inbound.purchase_order_line / purchase_order_line_tenant_id_warehouse_id_purchase_order__fkey / FOREIGN KEY (tenant_id, warehouse_id, purchase_order_id) REFERENCES inbound.purchase_order(tenant_id, warehouse_id, id)
- inventory.inventory_balance / inventory_balance_status_fkey / FOREIGN KEY (status) REFERENCES inventory.inventory_status_definition(code)
- inventory.inventory_balance / inventory_balance_tenant_id_warehouse_id_detail_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, detail_id) REFERENCES inventory.lpn_detail(tenant_id, warehouse_id, id)
- inventory.inventory_balance / inventory_balance_warehouse_id_location_id_fkey / FOREIGN KEY (warehouse_id, location_id) REFERENCES facility.location_master(warehouse_id, id)
- inventory.inventory_lpn / inventory_lpn_tenant_id_warehouse_id_fkey / FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
- inventory.inventory_transaction / inventory_transaction_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- inventory.inventory_transaction / inventory_transaction_from_status_fkey / FOREIGN KEY (from_status) REFERENCES inventory.inventory_status_definition(code)
- inventory.inventory_transaction / inventory_transaction_tenant_id_warehouse_id_balance_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
- inventory.inventory_transaction / inventory_transaction_tenant_id_warehouse_id_peer_balance__fkey / FOREIGN KEY (tenant_id, warehouse_id, peer_balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
- inventory.inventory_transaction / inventory_transaction_to_status_fkey / FOREIGN KEY (to_status) REFERENCES inventory.inventory_status_definition(code)
- inventory.inventory_transaction / inventory_transaction_warehouse_id_from_location_id_fkey / FOREIGN KEY (warehouse_id, from_location_id) REFERENCES facility.location_master(warehouse_id, id)
- inventory.inventory_transaction / inventory_transaction_warehouse_id_to_location_id_fkey / FOREIGN KEY (warehouse_id, to_location_id) REFERENCES facility.location_master(warehouse_id, id)
- master.item_master / item_master_tenant_id_category_id_fkey / FOREIGN KEY (tenant_id, category_id) REFERENCES master.item_category(tenant_id, id)
- master.item_master / item_master_tenant_id_fkey / FOREIGN KEY (tenant_id) REFERENCES tenant.tenant_master(id)

Selected index definitions

- CREATE UNIQUE INDEX location_code_per_warehouse ON facility.location_master USING btree (warehouse_id, code)
- CREATE UNIQUE INDEX location_master_pkey ON facility.location_master USING btree (id)
- CREATE INDEX location_zone_catalog_idx ON facility.location_master USING btree (warehouse_id, zone_id, code)
- CREATE UNIQUE INDEX warehouse_location_identity ON facility.location_master USING btree (warehouse_id, id)
- CREATE INDEX asn_by_order_idx ON inbound.asn USING btree (tenant_id, warehouse_id, purchase_order_id)
- CREATE UNIQUE INDEX asn_pkey ON inbound.asn USING btree (id)
- CREATE UNIQUE INDEX asn_tenant_id_warehouse_id_code_key ON inbound.asn USING btree (tenant_id, warehouse_id, code)
- CREATE UNIQUE INDEX asn_tenant_id_warehouse_id_external_id_key ON inbound.asn USING btree (tenant_id, warehouse_id, external_id)
- CREATE UNIQUE INDEX asn_tenant_id_warehouse_id_id_key ON inbound.asn USING btree (tenant_id, warehouse_id, id)
- CREATE UNIQUE INDEX asn_tenant_id_warehouse_id_purchase_order_id_id_key ON inbound.asn USING btree (tenant_id, warehouse_id, purchase_order_id, id)
- CREATE INDEX asn_line_by_order_line_idx ON inbound.asn_line USING btree (tenant_id, warehouse_id, purchase_order_line_id)
- CREATE UNIQUE INDEX asn_line_pkey ON inbound.asn_line USING btree (id)
- CREATE UNIQUE INDEX asn_line_tenant_id_warehouse_id_asn_id_line_number_key ON inbound.asn_line USING btree (tenant_id, warehouse_id, asn_id, line_number)
- CREATE UNIQUE INDEX asn_line_tenant_id_warehouse_id_asn_id_purchase_order_line__key ON inbound.asn_line USING btree (tenant_id, warehouse_id, asn_id, purchase_order_line_id, id)
- CREATE UNIQUE INDEX asn_line_tenant_id_warehouse_id_id_key ON inbound.asn_line USING btree (tenant_id, warehouse_id, id)

## erd-fulfillment

A line joins a dependent table to its referenced table. Some connections go through bridge tables outside this view.

- inventory.reservation / reservation_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- inventory.reservation / reservation_tenant_id_warehouse_id_balance_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
- inventory.reservation / reservation_tenant_id_warehouse_id_item_id_demand_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, item_id, demand_id) REFERENCES inventory.demand_reference(tenant_id, warehouse_id, item_id, id)
- outbound.outbound_order / outbound_order_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- outbound.outbound_order / outbound_order_destination_company_id_tenant_id_fkey / FOREIGN KEY (destination_company_id, tenant_id) REFERENCES tenant.company_master(id, tenant_id)
- outbound.outbound_order / outbound_order_destination_warehouse_id_destination_compan_fkey / FOREIGN KEY (destination_warehouse_id, destination_company_id) REFERENCES facility.warehouse_master(id, company_id)
- outbound.outbound_order / outbound_order_order_type_fkey / FOREIGN KEY (order_type) REFERENCES outbound.order_type(code)
- outbound.outbound_order / outbound_order_priority_fkey / FOREIGN KEY (priority) REFERENCES outbound.order_priority(code)
- outbound.outbound_order / outbound_order_service_level_fkey / FOREIGN KEY (service_level) REFERENCES outbound.order_service_level(code)
- outbound.outbound_order / outbound_order_tenant_id_customer_id_fkey / FOREIGN KEY (tenant_id, customer_id) REFERENCES master.customer_master(tenant_id, id)
- outbound.outbound_order / outbound_order_tenant_id_destination_address_id_fkey / FOREIGN KEY (tenant_id, destination_address_id) REFERENCES master.address_master(tenant_id, id)
- outbound.outbound_order / outbound_order_tenant_id_route_id_fkey / FOREIGN KEY (tenant_id, route_id) REFERENCES master.route_master(tenant_id, id)
- outbound.outbound_order / outbound_order_tenant_id_store_id_fkey / FOREIGN KEY (tenant_id, store_id) REFERENCES master.store_master(tenant_id, id)
- outbound.outbound_order / outbound_order_tenant_id_supplier_id_fkey / FOREIGN KEY (tenant_id, supplier_id) REFERENCES master.supplier_master(tenant_id, id)
- outbound.outbound_order / outbound_order_tenant_id_warehouse_id_fkey / FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
- outbound.outbound_order_line / outbound_order_line_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- outbound.outbound_order_line / outbound_order_line_tenant_id_item_id_fkey / FOREIGN KEY (tenant_id, item_id) REFERENCES master.item_master(tenant_id, id)
- outbound.outbound_order_line / outbound_order_line_tenant_id_warehouse_id_order_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, order_id) REFERENCES outbound.outbound_order(tenant_id, warehouse_id, id)
- packing.carton / carton_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- packing.carton / carton_dock_profile_fk / FOREIGN KEY (tenant_id, warehouse_id, dock_profile_location_id) REFERENCES config.location_profile(tenant_id, warehouse_id, location_id)
- packing.carton / carton_execution_location_fk / FOREIGN KEY (tenant_id, warehouse_id, execution_location_id) REFERENCES task.execution_location(tenant_id, warehouse_id, location_id)
- packing.carton / carton_tenant_id_warehouse_id_carton_type_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, carton_type_id) REFERENCES packing.carton_type(tenant_id, warehouse_id, id)
- packing.carton / carton_tenant_id_warehouse_id_lpn_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, lpn_id) REFERENCES inventory.inventory_lpn(tenant_id, warehouse_id, id)
- packing.carton / carton_tenant_id_warehouse_id_session_id_order_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, session_id, order_id) REFERENCES packing.station_session(tenant_id, warehouse_id, id, order_id)
- picking.confirmation / confirmation_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- picking.confirmation / confirmation_tenant_id_warehouse_id_container_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, container_id) REFERENCES picking.container(tenant_id, warehouse_id, id)
- picking.confirmation / confirmation_tenant_id_warehouse_id_destination_balance_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, destination_balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
- picking.confirmation / confirmation_tenant_id_warehouse_id_source_balance_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, source_balance_id) REFERENCES inventory.inventory_balance(tenant_id, warehouse_id, id)
- picking.confirmation / confirmation_tenant_id_warehouse_id_task_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, task_id) REFERENCES task.work_task(tenant_id, warehouse_id, id)
- picking.confirmation / confirmation_tenant_id_warehouse_id_wave_id_allocation_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, wave_id, allocation_id) REFERENCES wave.allocation_result(tenant_id, warehouse_id, wave_id, id)
- shipping.shipment / shipment_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- shipping.shipment / shipment_tenant_id_carrier_id_fkey / FOREIGN KEY (tenant_id, carrier_id) REFERENCES master.carrier_master(tenant_id, id)
- shipping.shipment / shipment_tenant_id_warehouse_id_fkey / FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
- shipping.shipment_carton / shipment_carton_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- shipping.shipment_carton / shipment_carton_tenant_id_warehouse_id_carton_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, carton_id) REFERENCES packing.carton(tenant_id, warehouse_id, id)

Selected index definitions

- CREATE INDEX live_reservations_by_balance_idx ON inventory.reservation USING btree (tenant_id, warehouse_id, balance_id, expires_at) WHERE ((status)::text = 'ACTIVE'::text)
- CREATE UNIQUE INDEX reservation_pkey ON inventory.reservation USING btree (id)
- CREATE UNIQUE INDEX reservation_tenant_id_warehouse_id_id_key ON inventory.reservation USING btree (tenant_id, warehouse_id, id)
- CREATE INDEX reservations_by_demand_idx ON inventory.reservation USING btree (tenant_id, warehouse_id, demand_id)
- CREATE UNIQUE INDEX outbound_external_ref_idx ON outbound.outbound_order USING btree (tenant_id, warehouse_id, source_system, external_reference) WHERE (external_reference IS NOT NULL)
- CREATE UNIQUE INDEX outbound_order_pkey ON outbound.outbound_order USING btree (id)
- CREATE UNIQUE INDEX outbound_order_tenant_id_warehouse_id_code_key ON outbound.outbound_order USING btree (tenant_id, warehouse_id, code)
- CREATE UNIQUE INDEX outbound_order_tenant_id_warehouse_id_id_key ON outbound.outbound_order USING btree (tenant_id, warehouse_id, id)
- CREATE INDEX outbound_planner_idx ON outbound.outbound_order USING btree (tenant_id, warehouse_id, status, requested_ship_date, priority, id)
- CREATE INDEX outbound_line_order_idx ON outbound.outbound_order_line USING btree (tenant_id, warehouse_id, order_id, id)
- CREATE UNIQUE INDEX outbound_order_line_pkey ON outbound.outbound_order_line USING btree (id)
- CREATE UNIQUE INDEX outbound_order_line_tenant_id_warehouse_id_order_id_id_key ON outbound.outbound_order_line USING btree (tenant_id, warehouse_id, order_id, id)
- CREATE UNIQUE INDEX outbound_order_line_tenant_id_warehouse_id_order_id_id_orde_key ON outbound.outbound_order_line USING btree (tenant_id, warehouse_id, order_id, id, ordered_quantity)
- CREATE UNIQUE INDEX outbound_order_line_tenant_id_warehouse_id_order_id_item_id_key ON outbound.outbound_order_line USING btree (tenant_id, warehouse_id, order_id, item_id, lot_code, min_shelf_life_days) NULLS NOT DISTINCT
- CREATE UNIQUE INDEX outbound_order_line_tenant_id_warehouse_id_order_id_line_re_key ON outbound.outbound_order_line USING btree (tenant_id, warehouse_id, order_id, line_reference)

## erd-evidence

A line joins a dependent table to its referenced table. Some connections go through bridge tables outside this view.

- audit.audit_event / audit_event_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- event.delivery_attempt / delivery_attempt_tenant_id_warehouse_id_delivery_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, delivery_id) REFERENCES event.outbox_delivery(tenant_id, warehouse_id, id)
- event.outbox_delivery / outbox_delivery_tenant_id_warehouse_id_event_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, event_id) REFERENCES event.outbox_event(tenant_id, warehouse_id, id)
- event.outbox_delivery / outbox_delivery_tenant_id_warehouse_id_subscription_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, subscription_id) REFERENCES event.delivery_subscription(tenant_id, warehouse_id, id)
- event.outbox_event / outbox_event_tenant_id_warehouse_id_fkey / FOREIGN KEY (tenant_id, warehouse_id) REFERENCES config.operating_warehouse(tenant_id, warehouse_id)
- integration.message / message_received_by_fkey / FOREIGN KEY (received_by) REFERENCES iam.user_profile(id)
- integration.message / message_tenant_id_warehouse_id_system_id_interface_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, system_id, interface_id) REFERENCES integration.interface_definition(tenant_id, warehouse_id, system_id, id)
- integration.message_attempt / message_attempt_tenant_id_warehouse_id_message_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, message_id) REFERENCES integration.message(tenant_id, warehouse_id, id)
- recovery.approval / approval_actor_id_fkey / FOREIGN KEY (actor_id) REFERENCES iam.user_profile(id)
- recovery.approval / approval_tenant_id_warehouse_id_request_id_revision_digest_fkey / FOREIGN KEY (tenant_id, warehouse_id, request_id, revision, digest) REFERENCES recovery.plan(tenant_id, warehouse_id, request_id, revision, digest)
- recovery.attempt / attempt_executor_id_fkey / FOREIGN KEY (executor_id) REFERENCES iam.user_profile(id)
- recovery.attempt / attempt_tenant_id_warehouse_id_request_id_revision_fkey / FOREIGN KEY (tenant_id, warehouse_id, request_id, revision) REFERENCES recovery.approval(tenant_id, warehouse_id, request_id, revision)
- recovery.attempt / attempt_tenant_id_warehouse_id_request_id_revision_sequenc_fkey / FOREIGN KEY (tenant_id, warehouse_id, request_id, revision, sequence) REFERENCES recovery.plan_step(tenant_id, warehouse_id, request_id, revision, sequence)
- recovery.request / request_requester_id_fkey / FOREIGN KEY (requester_id) REFERENCES iam.user_profile(id)
- recovery.request / request_tenant_id_warehouse_id_incident_id_investigation_i_fkey / FOREIGN KEY (tenant_id, warehouse_id, incident_id, investigation_id) REFERENCES support.investigation(tenant_id, warehouse_id, incident_id, id)
- support.evidence / evidence_source_permission_fkey / FOREIGN KEY (source_permission) REFERENCES iam.permission_master(code)
- support.evidence / evidence_tenant_id_warehouse_id_document_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, document_id) REFERENCES knowledge.document(tenant_id, warehouse_id, id)
- support.evidence / evidence_tenant_id_warehouse_id_investigation_id_step_fkey / FOREIGN KEY (tenant_id, warehouse_id, investigation_id, step) REFERENCES support.investigation_step(tenant_id, warehouse_id, investigation_id, sequence)
- support.evidence / evidence_tenant_id_warehouse_id_query_history_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, query_history_id) REFERENCES workbench.query_history(tenant_id, warehouse_id, id) ON DELETE SET NULL (query_history_id)
- support.evidence / evidence_tenant_id_warehouse_id_validation_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, validation_id) REFERENCES workbench.validation(tenant_id, warehouse_id, id) ON DELETE SET NULL (validation_id)
- support.incident / incident_assignee_id_fkey / FOREIGN KEY (assignee_id) REFERENCES iam.user_profile(id)
- support.incident / incident_category_fkey / FOREIGN KEY (category) REFERENCES support.category(code)
- support.incident / incident_created_by_fkey / FOREIGN KEY (created_by) REFERENCES iam.user_profile(id)
- support.incident / incident_source_permission_fkey / FOREIGN KEY (source_permission) REFERENCES iam.permission_master(code)
- support.incident / incident_tenant_id_warehouse_id_fkey / FOREIGN KEY (tenant_id, warehouse_id) REFERENCES workbench.warehouse_scope(tenant_id, warehouse_id)
- support.investigation / investigation_requested_by_fkey / FOREIGN KEY (requested_by) REFERENCES iam.user_profile(id)
- support.investigation / investigation_tenant_id_warehouse_id_incident_id_baseline__fkey / FOREIGN KEY (tenant_id, warehouse_id, incident_id, baseline_id) REFERENCES support.investigation(tenant_id, warehouse_id, incident_id, id)
- support.investigation / investigation_tenant_id_warehouse_id_incident_id_fkey / FOREIGN KEY (tenant_id, warehouse_id, incident_id) REFERENCES support.incident(tenant_id, warehouse_id, id)

Selected index definitions

- CREATE INDEX audit_event_actor_idx ON audit.audit_event USING btree (actor_id)
- CREATE INDEX audit_event_correlation_idx ON audit.audit_event USING btree (correlation_id)
- CREATE UNIQUE INDEX audit_event_pkey ON audit.audit_event USING btree (id)
- CREATE INDEX audit_event_tenant_time_idx ON audit.audit_event USING btree (tenant_id, occurred_at DESC, id DESC)
- CREATE INDEX audit_event_time_idx ON audit.audit_event USING btree (occurred_at DESC, id DESC)
- CREATE INDEX audit_event_warehouse_time_idx ON audit.audit_event USING btree (warehouse_id, occurred_at DESC, id DESC)
- CREATE INDEX audit_master_entity_history_idx ON audit.audit_event USING btree (tenant_id, entity_type, entity_id, occurred_at DESC)
- CREATE UNIQUE INDEX delivery_attempt_pkey ON event.delivery_attempt USING btree (id)
- CREATE UNIQUE INDEX delivery_attempt_tenant_id_warehouse_id_delivery_id_attempt_key ON event.delivery_attempt USING btree (tenant_id, warehouse_id, delivery_id, attempt_number)
- CREATE UNIQUE INDEX delivery_attempt_tenant_id_warehouse_id_id_key ON event.delivery_attempt USING btree (tenant_id, warehouse_id, id)
- CREATE INDEX integration_delivery_event_idx ON event.outbox_delivery USING btree (tenant_id, warehouse_id, event_id)
- CREATE INDEX integration_delivery_queue_idx ON event.outbox_delivery USING btree (tenant_id, warehouse_id, available_at, id) WHERE ((status)::text = ANY ((ARRAY['QUEUED'::character varying, 'RETRY_WAIT'::character varying])::text[]))
- CREATE UNIQUE INDEX outbox_delivery_pkey ON event.outbox_delivery USING btree (id)
- CREATE UNIQUE INDEX outbox_delivery_tenant_id_warehouse_id_id_key ON event.outbox_delivery USING btree (tenant_id, warehouse_id, id)
- CREATE UNIQUE INDEX outbox_delivery_tenant_id_warehouse_id_subscription_id_even_key ON event.outbox_delivery USING btree (tenant_id, warehouse_id, subscription_id, event_id)
