# High-Level Design

## Logical deployment
The browser loads a React SPA through Caddy. The public path adds an ngrok HTTPS endpoint. Caddy routes application APIs to Spring and the approved realm paths to Keycloak. It serves the frontend and keeps the API, browser origin and public realm consistent.
@figure system | Application, identity, persistence and internal AI service boundaries.

## Application and data
Spring Boot owns business transactions and writes PostgreSQL records organized by domain and scope. Flyway manages application schema history. Keycloak uses separate identity storage. The application uses different database roles for migration and runtime, with a separate restricted Workbench connection.

## Asynchronous work
The scheduler persists job definitions and attempts. The integration module manages approved interfaces and delivery. The PostgreSQL outbox couples eligible business events to the same transaction and preserves delivery attempts for diagnosis. Device simulation shares typed automation contracts and keeps message acknowledgement separate from physical work confirmation.
@figure operations | Scheduler attempts, transactional events, delivery and simulator acknowledgements.

## AI orchestration
Spring authorizes requests and tools. FastAPI validates internal typed calls. Gemini is an optional local provider, with bounded input and evidence. Copilot, the SQL Workbench, Support Engineer, Recovery and Intelligence retain separate permissions and data boundaries.
@figure ai | Authorization and evidence remain in the application domain.

## Delivery and evidence
The GitHub workflow runs regression and isolated PostgreSQL and browser checks, then builds and checks the images. The container publication workflow requires the release checks and approval. Windows demonstration is an independently verified native deployment on the laptop.
@figure delivery | Test, scan and delivery controls.
