package com.warehouseos.operations;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;
import com.warehouseos.iam.Scope;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named="WAREHOUSE_TEST_POSTGRES",matches="true")
@EnabledIfEnvironmentVariable(named="WAREHOUSE_TEST_ADMIN_TOKEN",matches=".+")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class ConsoleAcceptanceTest {
    private static HttpServer receiver;
    private static final AtomicBoolean acknowledge=new AtomicBoolean();
    private static final AtomicInteger transfers=new AtomicInteger();
    private static final Set<String> accepted=ConcurrentHashMap.newKeySet();
    private static final Map<String,Object> CONFIRMED=Map.of("confirmed",true,"reason","Local acceptance");

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate sql;
    @Autowired JobQueue queue;
    @Autowired com.warehouseos.inbound.OpsDatabase operations;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired JobHandlers handlers;
    @Autowired OperationalAlerts alerts;
    @Autowired OutboxDelivery outbox;
    @Autowired OutboxWorker delivery;
    @Autowired InboundProcessing inbound;
    private final HttpClient http=HttpClient.newHttpClient();
    private long tenant,warehouse,company,role;
    private final java.util.List<Long> serviceUsers=new java.util.ArrayList<>();

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry registry) {
        String url=System.getenv("WAREHOUSE_DB_URL");
        assertThat(url).matches("jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/warehouse_os_test");
        registry.add("spring.datasource.url",()->url);
        registry.add("spring.flyway.url",()->url);
        registry.add("spring.datasource.hikari.maximum-pool-size",()->3);
        registry.add("WAREHOUSE_ENDPOINT_ACCEPTANCE",()->"http://127.0.0.1:"+receiver.getAddress().getPort()+"/receive");
        registry.add("WAREHOUSE_ENDPOINT_REJECTED",()->"http://localhost:"+receiver.getAddress().getPort()+"/receive");
    }

    @BeforeAll
    static void receiver() throws Exception {
        receiver=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        receiver.createContext("/receive",request->{
            String event=request.getRequestHeaders().getFirst("X-WarehouseOS-Event-ID");
            if (!"POST".equals(request.getRequestMethod()) || event==null
                    || !event.equals(request.getRequestHeaders().getFirst("Idempotency-Key"))) {
                request.sendResponseHeaders(400,-1);request.close();return;
            }
            request.getRequestBody().readAllBytes();
            transfers.incrementAndGet();
            accepted.add(event);
            if (acknowledge.get()) request.getResponseHeaders().set("X-WarehouseOS-Acknowledgement",event);
            request.sendResponseHeaders(204,-1);request.close();
        });
        receiver.start();
    }

    @AfterAll static void stopReceiver() { if (receiver!=null) receiver.stop(0); }

    @Test
    void persistsSchedulesClaimsAndRecoveryWithScopedOperatorControls() throws Exception {
        fixture();
        String root=base("console");
        String host="HOST-"+warehouse;
        long hostId=identifier(post(root+"/hosts",Map.of("code",host,"environment","TEST","application","WAREHOUSEOS",
                "capabilities",List.of("HEALTH_CHECK")),200));
        assertThat(call("GET",root+"/jobs",null,null,null,"").statusCode()).isEqualTo(401);
        assertThat(call("POST",root+"/jobs",null,null,job("DENIED",hostId),System.getenv("WAREHOUSE_TEST_VIEWER_TOKEN")).statusCode()).isEqualTo(403);
        long prerequisite=identifier(post(root+"/jobs",job("PREREQUISITE",hostId),200));
        long follow=identifier(post(root+"/jobs",job("FOLLOW",hostId),200));
        post(root+"/dependencies",Map.of("jobId",follow,"prerequisiteId",prerequisite),200);
        post(root+"/dependencies",Map.of("jobId",prerequisite,"prerequisiteId",follow),409);
        queue.heartbeat(host);
        assertThat(request("GET",root+"/hosts/"+hostId,null,null,null,200).path("status").asString()).isEqualTo("ONLINE");
        var now=Instant.now().truncatedTo(ChronoUnit.MILLIS);
        post(root+"/schedules",Map.of("jobId",prerequisite,"kind","ONCE","firstAt",now.minusSeconds(200).toString(),
                "timeZone","Asia/Kolkata","misfire","SKIP","enabled",true),200);
        queue.enqueueDue(now);
        assertThat(sql.queryForObject("SELECT count(*) FROM scheduler.job_execution WHERE job_id=? AND status='MISFIRED'",
                Long.class,prerequisite)).isEqualTo(1);
        request("POST",root+"/jobs/"+follow+"/hold","0",null,CONFIRMED,200);
        request("POST",root+"/jobs/"+follow+"/run","1","blocked-held",CONFIRMED,409);
        request("POST",root+"/jobs/"+follow+"/resume","1",null,CONFIRMED,200);
        long waiting=identifier(request("POST",root+"/jobs/"+follow+"/run","2","operator-follow",CONFIRMED,200));
        var clock=Instant.now().plusSeconds(1);
        assertThat(queue.claim(host,clock)).isNull();
        assertThat(identifier(request("POST",root+"/jobs/"+follow+"/run","2","operator-follow",CONFIRMED,200))).isEqualTo(waiting);
        request("POST",root+"/jobs/"+prerequisite+"/run","0","operator-first",CONFIRMED,200);
        var maintenance=post(root+"/maintenance",Map.of("startsAt",now.minusSeconds(10).toString(),
                "endsAt",now.plusSeconds(600).toString(),"reason","Test maintenance"),200);
        assertThat(queue.claim(host,Instant.now().plusSeconds(1))).isNull();
        request("POST",root+"/maintenance/"+identifier(maintenance)+"/deactivate","0",null,CONFIRMED,200);
        JobQueue.Claim work;
        clock=Instant.now().plusSeconds(1);
        Instant claimTime=clock;
        try (var team=Executors.newVirtualThreadPerTaskExecutor()) {
            var a=team.submit(()->queue.claim(host,claimTime));
            var b=team.submit(()->queue.claim(host,claimTime));
            var first=a.get();
            var second=b.get();
            assertThat(first==null ^ second==null).isTrue();
            work=first==null?second:first;
        }
        long checks=handlers.get(work.handler()).run(new JobHandlers.Work(work.scope(),work.execution(),work.correlation(),work.parameters()));
        assertThat(checks).isGreaterThan(8);
        queue.finish(work,"SUCCEEDED","HANDLER_COMPLETED",checks,clock.plusSeconds(1));
        var lost=queue.claim(host,clock.plusSeconds(2));
        assertThat(lost.execution()).isEqualTo(waiting);
        var restartedQueue=new JobQueue(operations,json);
        var afterCrash=clock.plusSeconds(30);
        var recovered=new org.springframework.transaction.support.TransactionTemplate(transactions)
                .execute(transaction->restartedQueue.recoverExpired(afterCrash));
        assertThat(recovered).isGreaterThanOrEqualTo(1);
        queue.finish(lost,"SUCCEEDED","STALE_RESULT",1L,clock.plusSeconds(31));
        assertThat(request("GET",root+"/executions/"+waiting,null,null,null,200).path("status").asString()).isEqualTo("STALE");
        var retried=request("POST",root+"/executions/"+waiting+"/retry","2",null,CONFIRMED,200);
        assertThat(retried.path("status").asString()).isEqualTo("QUEUED");
        var overdue=queue.claim(host,clock.plusSeconds(31));
        queue.finish(overdue,"FAILED","INTERRUPTED",null,overdue.deadline().plusSeconds(1));
        assertThat(request("GET",root+"/executions/"+waiting,null,null,null,200).path("status").asString()).isEqualTo("TIMED_OUT");
        alerts.observe();
        alerts.observe();
        var findings=request("GET",root+"/alerts?q=JOB_TIMED_OUT",null,null,null,200).path("items");
        assertThat(findings.size()).isEqualTo(1);
        var alert=findings.get(0);
        request("POST",root+"/alerts/"+identifier(alert)+"/acknowledge",alert.path("version").asString(),null,CONFIRMED,200);
        sql.update("UPDATE scheduler.execution_host SET heartbeat_at=clock_timestamp()-interval '45 seconds' WHERE id=?",hostId);
        assertThat(request("GET",root+"/hosts/"+hostId,null,null,null,200).path("status").asString()).isEqualTo("STALE");
        alerts.observe();
        assertThat(request("GET",root+"/alerts?q=MISSING_HOST_HEARTBEAT",null,null,null,200).path("items").size()).isEqualTo(1);
        long cancel=identifier(request("POST",root+"/jobs/"+prerequisite+"/run","0","cancel-pending",CONFIRMED,200));
        var running=queue.claim(host,Instant.now().plusSeconds(1));
        assertThat(running.execution()).isEqualTo(cancel);
        assertThat(request("POST",root+"/executions/"+cancel+"/cancel","1",null,CONFIRMED,200).path("status").asString())
                .isEqualTo("CANCEL_REQUESTED");
        queue.finish(running,"SUCCEEDED","HANDLER_COMPLETED",1L,Instant.now().plusSeconds(2));
        assertThat(request("GET",root+"/executions/"+cancel,null,null,null,200).path("result_code").asString())
                .isEqualTo("FINISHED_AFTER_CANCEL_REQUEST");
        assertThat(request("GET",root+"/health-results?status=PASS",null,null,null,200).path("items").size()).isPositive();
        var checkpoint=Instant.now();
        var recurring=post(root+"/schedules",Map.of("jobId",follow,"kind","INTERVAL","intervalSeconds",60,
                "firstAt",checkpoint.minusSeconds(180).toString(),"timeZone","Asia/Kolkata","misfire","FIRE_ONCE","enabled",true),200);
        long schedule=identifier(recurring);
        queue.enqueueDue(checkpoint);
        new org.springframework.transaction.support.TransactionTemplate(transactions)
                .executeWithoutResult(transaction->restartedQueue.enqueueDue(checkpoint));
        assertThat(sql.queryForObject("SELECT count(*) FROM scheduler.job_execution WHERE schedule_id=? AND status='QUEUED'",
                Long.class,schedule)).isEqualTo(1);
        assertThat(Instant.parse(request("GET",root+"/schedules/"+schedule,null,null,null,200).path("next_at").asString()))
                .isAfter(checkpoint);
        var correlation=UUID.randomUUID();
        sql.update("""
                INSERT INTO monitoring.operational_log(tenant_id,warehouse_id,service,severity,code,correlation_id,created_at)
                VALUES (?,?,'scheduler','INFO','ARCHIVABLE',?,clock_timestamp()-interval '100 days')
                """,tenant,warehouse,correlation);
        assertThat(handlers.get("OPERATIONAL_RETENTION").run(new JobHandlers.Work(new Scope(tenant,company,warehouse),0,correlation,
                json.createObjectNode().put("days",90)))).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT count(*) FROM monitoring.operational_log_archive WHERE correlation_id=?",Long.class,correlation))
                .isEqualTo(1);
    }

    @Test
    void deliversAtLeastOnceAndRequiresAcknowledgementBeforeCheckpointing() throws Exception {
        fixture();
        var scope=new Scope(tenant,company,warehouse);
        String root=base("integration");
        long system=identifier(post(root+"/systems",Map.of("code","SIMULATED","name","Controlled local receiver"),200));
        post(root+"/endpoints",Map.of("code","REJECTED","systemId",system,"destinationRef","REJECTED"),400);
        long endpoint=identifier(post(root+"/endpoints",Map.of("code","INBOUND-HTTP","systemId",system,"destinationRef","ACCEPTANCE"),200));
        long revision=identifier(request("PUT",root+"/interfaces","0",null,com.warehouseos.inbound.OpsDatabase.v("code","SHIPMENT-SUBSCRIPTION","systemId",system,
                "direction","OUTBOUND","transactionType","BUSINESS_EVENT","transport","HTTP","schemaVersion",1,"endpointId",endpoint,
                "acknowledgement","EVENT_ID","timeoutSeconds",3,"maxAttempts",2,"initialRetrySeconds",1),200));
        post(root+"/subscriptions",Map.of("interfaceId",revision,"eventType","shipment.confirmed","afterEventId",0),200);
        long event=sql.queryForObject("""
                INSERT INTO event.outbox_event(tenant_id,warehouse_id,event_type,aggregate_type,aggregate_id,correlation_id,payload)
                VALUES (?,?,'shipment.confirmed','test_envelope',1,?,'{"fixture":"simulated event transport only"}') RETURNING id
                """,Long.class,tenant,warehouse,UUID.randomUUID());
        transfers.set(0);accepted.clear();acknowledge.set(false);
        assertThat(outbox.materialize(scope)).isEqualTo(1);
        var first=outbox.claim(scope);
        assertThat(delivery.send(first).error()).isEqualTo("ACK_MISSING");
        // Mimic termination after the real receiver accepted the bytes but before local acknowledgement recording.
        sql.update("UPDATE event.outbox_delivery SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",first.delivery());
        var recovered=outbox.claim(scope);
        outbox.finish(recovered,delivery.send(recovered));
        assertThat(sql.queryForObject("SELECT status FROM event.outbox_delivery WHERE id=?",String.class,first.delivery())).isEqualTo("DEAD_LETTER");
        assertThat(sql.queryForObject("SELECT count(*) FROM event.delivery_checkpoint WHERE tenant_id=?",Long.class,tenant)).isZero();
        assertThat(transfers.get()).isEqualTo(2);
        assertThat(accepted).containsExactly(Long.toString(event));
        var record=request("GET",root+"/deliveries/"+first.delivery(),null,null,null,200);
        request("POST",root+"/deliveries/"+first.delivery()+"/replay",record.path("version").asString(),null,CONFIRMED,200);
        acknowledge.set(true);
        var replayed=outbox.claim(scope);
        outbox.finish(replayed,delivery.send(replayed));
        assertThat(transfers.get()).isEqualTo(3);
        assertThat(accepted).containsExactly(Long.toString(event));
        assertThat(sql.queryForObject("SELECT status FROM event.outbox_delivery WHERE id=?",String.class,first.delivery())).isEqualTo("ACKNOWLEDGED");
        assertThat(sql.queryForObject("SELECT last_confirmed_event_id FROM event.delivery_checkpoint WHERE tenant_id=?",Long.class,tenant)).isEqualTo(event);
        assertThat(sql.queryForObject("SELECT count(*) FROM inventory.inventory_transaction WHERE tenant_id=?",Long.class,tenant)).isZero();
    }

    @Test
    @EnabledIfEnvironmentVariable(named="WAREHOUSE_TEST_SOURCE_CLIENT_ID",matches=".+")
    void appliesSignedExternalJsonAndCsvThroughWarehouseBusinessPermissions() throws Exception {
        fixture();
        String root=base("integration");
        var source=provision(root,"WAREHOUSE_TEST_SOURCE_SUBJECT","WAREHOUSE_TEST_SOURCE_CLIENT_ID","External acceptance source");
        var processor=provision(root,"WAREHOUSE_TEST_PROCESSOR_SUBJECT","WAREHOUSE_OPERATIONS_CLIENT_ID","Integration acceptance worker");
        role=identifier(post("/api/v1/iam/roles",Map.of("code","OPS_TEST_"+warehouse,"name","Scoped receipt import service",
                "scope","WAREHOUSE","permissions",List.of("inbound.write")),201));
        post("/api/v1/iam/users/"+processor.path("user_id").asString()+"/grants",Map.of("roleId",role,"tenantId",tenant,"warehouseId",warehouse),201);
        long system=identifier(post(root+"/systems",Map.of("code","CONTROLLED","name","Simulated purchase system","identityId",identifier(source)),200));
        long mapping=identifier(request("PUT",root+"/transformations","0",null,
                Map.of("code","PURCHASE","aliases",Map.of("externalCode","code")),200));
        long jsonId=interfaceId(root,system,mapping,"JSON-PO","REST_JSON");
        long csvId=interfaceId(root,system,null,"CSV-PO","CSV");
        String master="/api/v1/master/tenants/"+tenant;
        long supplier=identifier(post(master+"/suppliers",Map.of("status","ACTIVE","attributes",Map.of("code","VENDOR","name","Local vendor")),201));
        long item=identifier(post(master+"/items",Map.of("status","ACTIVE","attributes",Map.of(
                "code","ITEM","name","Test item","baseUom","EA","lotControlled",false,"serialControlled",false,
                "expirationRequired",false,"hazmat",false,"temperatureControlled",false,"conveyable",true)),201));
        post(master+"/items/"+item+"/warehouses/"+warehouse+"/assignments",Map.of("status","ACTIVE",
                "attributes",Map.of("pickMode","EACH","replenishmentEnabled",false)),201);
        String expected=java.time.LocalDate.now().plusDays(1).toString();
        var lines=List.of(Map.of("itemId",item,"uom","EA","quantity","2"));
        String jsonBody=json.writeValueAsString(Map.of("externalCode","INT-JSON","externalId","ORDER-EXT-JSON",
                "supplierId",supplier,"expectedDate",expected,"lines",lines));
        String csvBody="code,externalId,supplierId,expectedDate,lines\r\nINT-CSV,ORDER-EXT-CSV,"+supplier+","+expected+","+
                "\""+json.writeValueAsString(lines).replace("\"","\"\"")+"\"\r\n";
        String token=sourceToken();
        String endpoint=root+"/interfaces/"+jsonId+"/receive";
        long message=identifier(receive(endpoint,"source-json","application/json",jsonBody,token,200));
        assertThat(identifier(receive(endpoint,"source-json","application/json",jsonBody,token,200))).isEqualTo(message);
        receive(endpoint,"source-json","application/json",jsonBody.replace("INT-JSON","CONFLICT"),token,409);
        receive(root+"/interfaces/"+csvId+"/receive","source-csv","text/csv",csvBody,token,200);
        long bad=identifier(receive(endpoint,"invalid-fields","application/json",
                "{\"password\":\"acceptance-redaction-fixture\",\"code\":\"BAD\"}",token,200));
        receive(endpoint,"admin-cannot-ingest","application/json",jsonBody,System.getenv("WAREHOUSE_TEST_ADMIN_TOKEN"),403);
        receive(endpoint.replace("/warehouses/"+warehouse,"/warehouses/"+Long.MAX_VALUE),"wrong-scope","application/json",jsonBody,token,403);
        var job=new JobHandlers.Work(new Scope(tenant,company,warehouse),0,UUID.randomUUID(),json.createObjectNode());
        assertThat(inbound.run(job,null,false)).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT count(*) FROM inbound.purchase_order WHERE tenant_id=? AND code IN ('INT-JSON','INT-CSV')",
                Long.class,tenant)).isEqualTo(2);
        assertThat(request("GET",root+"/inbound/"+bad,null,null,null,200).path("error_code").asString()).isEqualTo("INVALID_TRANSFORMATION");
        var masked=request("GET",root+"/payloads/"+bad,null,null,null,200);
        assertThat(masked.toString()).doesNotContain("acceptance-redaction-fixture","password");
        var successful=request("GET",root+"/inbound/"+message,null,null,null,200);
        request("POST",root+"/inbound/"+message+"/replay",successful.path("version").asString(),null,CONFIRMED,200);
        assertThat(inbound.run(job,null,false)).isZero();
        assertThat(sql.queryForObject("SELECT count(*) FROM inbound.purchase_order WHERE tenant_id=?",Long.class,tenant)).isEqualTo(2);
        request("PUT","/api/v1/iam/users/"+source.path("user_id").asString(),null,null,
                Map.of("displayName","External acceptance source","enabled",false),200);
        receive(endpoint,"disabled-source","application/json",jsonBody,token,403);
    }

    private JsonNode provision(String root,String subject,String client,String name) throws Exception {
        var registered=post(root+"/service-accounts",Map.of("subject",System.getenv(subject),"clientId",System.getenv(client),"displayName",name),200);
        serviceUsers.add(Long.parseLong(registered.path("user_id").asString()));
        return registered;
    }

    private long interfaceId(String root,long system,Long mapping,String code,String transport) throws Exception {
        var data=new java.util.HashMap<String,Object>(Map.of("code",code,"systemId",system,"direction","INBOUND",
                "transactionType","PURCHASE_ORDER","transport",transport,"schemaVersion",1,"acknowledgement","HTTP_OK",
                "timeoutSeconds",5,"maxAttempts",2,"initialRetrySeconds",1));
        if (mapping!=null) data.put("mappingId",mapping);
        return identifier(request("PUT",root+"/interfaces","0",null,data,200));
    }

    private String sourceToken() throws Exception {
        String issuer=System.getenv("WAREHOUSE_OIDC_ISSUER");
        assertThat(issuer).startsWith("http://127.0.0.1:");
        var request=HttpRequest.newBuilder(URI.create(issuer+"/protocol/openid-connect/token"))
                .header("Content-Type","application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials&client_id="+System.getenv("WAREHOUSE_TEST_SOURCE_CLIENT_ID")
                        +"&client_secret="+System.getenv("WAREHOUSE_TEST_SOURCE_CLIENT_SECRET"))).build();
        var response=http.send(request,HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body()).path("access_token").asString();
    }

    private JsonNode receive(String path,String external,String type,String input,String token,int status) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Authorization","Bearer "+token)
                .header("Content-Type",type).header("X-Payload-Schema-Version","1").header("X-External-Message-ID",external)
                .POST(HttpRequest.BodyPublishers.ofString(input)).build();
        var result=http.send(request,HttpResponse.BodyHandlers.ofString());
        assertThat(result.statusCode()).as("%s %s",external,result.body()).isEqualTo(status);
        return json.readTree(result.body());
    }

    private Map<String,Object> job(String name,long host) {
        return Map.of("code",name,"handler","HEALTH_CHECK","hostId",host,"parameters",Map.of(),
                "priority",10,"timeoutSeconds",10,"graceSeconds",5,"maxAttempts",2);
    }

    private void fixture() throws Exception {
        tenant=identifier(post("/api/v1/tenants",Map.of("code","OPS_TEST_"+UUID.randomUUID().toString().substring(0,8).toUpperCase(),
                "name","Operations acceptance"),201));
        company=identifier(post("/api/v1/tenants/"+tenant+"/companies",Map.of("code","OPS","name","Company"),201));
        warehouse=identifier(post("/api/v1/companies/"+company+"/warehouses",Map.of("code","OPS","name","Warehouse"),201));
    }

    private String base(String area) {return "/api/v1/"+area+"/tenants/"+tenant+"/warehouses/"+warehouse;}
    private static long identifier(JsonNode value) { return Long.parseLong(value.path("id").asString()); }
    private JsonNode post(String path,Map<String,?> data,int status) throws Exception {return request("POST",path,null,null,data,status);}
    private JsonNode request(String method,String path,String version,String key,Map<String,?> data,int status) throws Exception {
        var response=call(method,path,version,key,data,System.getenv("WAREHOUSE_TEST_ADMIN_TOKEN"));
        assertThat(response.statusCode()).as("%s %s %s",method,path,response.body()).isEqualTo(status);
        return json.readTree(response.body());
    }
    private HttpResponse<String> call(String method,String path,String version,String key,Map<String,?> data,String token) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));
        if (token!=null && !token.isBlank()) request.header("Authorization","Bearer "+token);
        if (version!=null) request.header("If-Match","\""+version+"\"");
        if (key!=null) request.header("Idempotency-Key",key);
        if (data!=null) request.header("Content-Type","application/json");
        return http.send(request.method(method,data==null?HttpRequest.BodyPublishers.noBody():
                HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data))).build(),HttpResponse.BodyHandlers.ofString());
    }

    @AfterEach
    void removeFixtures() throws Exception {
        if (tenant==0) return;
        try (var owner=DriverManager.getConnection(System.getenv("WAREHOUSE_DB_URL"),System.getenv("WAREHOUSE_MIGRATION_USER"),
                System.getenv("WAREHOUSE_MIGRATION_PASSWORD"))) {
            assertThat(owner.getCatalog()).isEqualTo("warehouse_os_test");
            owner.setAutoCommit(false);
            try (var guard=owner.prepareStatement("SELECT code FROM tenant.tenant_master WHERE id=?")) {
                guard.setLong(1,tenant);
                try (var row=guard.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    assertThat(row.getString(1)).startsWith("OPS_TEST_");
                }
            }
            String[] tables={"monitoring.alert_history","monitoring.alert","monitoring.health_result","monitoring.health_check",
                    "monitoring.operational_log","monitoring.operational_log_archive","scheduler.job_attempt","scheduler.job_execution",
                    "scheduler.job_schedule","scheduler.job_dependency","scheduler.maintenance_window","scheduler.job_definition",
                    "scheduler.execution_host","scheduler.job_group","integration.replay_history","event.delivery_checkpoint",
                    "event.delivery_acknowledgement","event.delivery_attempt","event.outbox_delivery","event.delivery_subscription",
                    "integration.message_detail","integration.message_attempt","integration.message_payload","integration.message",
                    "integration.interface_definition","integration.transformation","integration.endpoint","integration.external_system",
                    "event.operation_key","event.outbox_event","inbound.purchase_order_schedule","inbound.purchase_order_line","inbound.purchase_order",
                    "master.item_warehouse","master.item_master","master.supplier_master","audit.security_event","iam.user_role","iam.user_warehouse",
                    "iam.user_tenant","config.operating_warehouse"};
            for (String table:tables) execute(owner,"DELETE FROM "+table+" WHERE tenant_id=?",tenant);
            execute(owner,"DELETE FROM audit.entity_change WHERE event_id IN (SELECT id FROM audit.audit_event WHERE tenant_id=?)",tenant);
            execute(owner,"DELETE FROM audit.audit_event WHERE tenant_id=?",tenant);
            for (long serviceUser:serviceUsers) {
                execute(owner,"DELETE FROM audit.security_event WHERE actor_id=?",serviceUser);
                execute(owner,"DELETE FROM iam.service_account WHERE user_id=?",serviceUser);
                execute(owner,"DELETE FROM iam.user_profile WHERE id=?",serviceUser);
            }
            if (role>0) execute(owner,"DELETE FROM iam.role_master WHERE id=?",role);
            if (warehouse>0) execute(owner,"DELETE FROM facility.warehouse_master WHERE id=?",warehouse);
            if (company>0) execute(owner,"DELETE FROM tenant.company_master WHERE id=?",company);
            execute(owner,"DELETE FROM tenant.tenant_master WHERE id=?",tenant);
            owner.commit();
        }
    }

    private static void execute(java.sql.Connection owner,String statement,long parameter) throws Exception {
        try (var delete=owner.prepareStatement(statement)) {delete.setLong(1,parameter);delete.executeUpdate();}
    }
}
