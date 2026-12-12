import fs from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { createRequire } from 'node:module';

const [runtimeModules, skillDirectory, python, staging] = process.argv.slice(2);
if (!staging) {
  throw new Error('Provide the runtime modules, presentation skill, Python and staging directory.');
}
process.env.RUNTIME_NODE_MODULES = runtimeModules;
const require = createRequire(path.join(runtimeModules, 'warehouseos-entry.cjs'));
const { Presentation, PresentationFile } = await import(pathToFileURL(require.resolve('@oai/artifact-tool')).href);
const { finalizePresentation, makeSpeakerNotesParagraphs } = await import(pathToFileURL(
  path.join(skillDirectory, 'container_tools/artifact_tool_utils.mjs'),
).href);
const repo = path.resolve(import.meta.dirname, '..', '..');
const output = path.join(repo, 'output/presentation');
const github = 'https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System';
const demo = 'https://cilantro-apple-cardinal.ngrok-free.dev';
const evidence = github + '/actions/runs/48941581759';
const deck = Presentation.create({ slideSize: { width: 1280, height: 720 } });

const slides = [
  ['WarehouseOS', 'AI-powered Enterprise Warehouse Management System',
    ['Receiving to dispatch', 'Scoped diagnostics and approved recovery', 'Prepared by Harsh Kumar'],
    'overview', 'Introduce the project as a working warehouse application. The screenshot comes from the synthetic application.'],
  ['A shipment can stall anywhere', 'Operators need to find the blocked step quickly.',
    ['An ASN may be missing or stock may not be put away.', 'A wave may have shortages or execution dependencies.', 'A staged shipment needs verified readiness and loading.'],
    'shipment-confirmed', 'Start with a shipping question and trace it back to inventory, release and execution evidence.'],
  ['The cost of fragmented evidence', 'Warehouse, identity and delivery records live in different workflows.',
    ['A stock count alone cannot explain available quantity.', 'Retries need stable request and delivery identifiers.', 'Sensitive actions need an actor, grant and audit trail.'],
    'deliveries', 'Explain the importance of a shared scope and reference across workflows. Avoid claiming quantified savings.'],
  ['One application from receipt to dispatch', 'The application connects physical execution and operational evidence.',
    ['Follow validated business state transitions.', 'Inspect source data, permitted actions and failed prerequisites.', 'Use a separate training identity for operational changes.'],
    'receiving', 'Show receiving as the opening operational action. Explain why the same order chain supports later support work.'],
  ['Evidence makes assistance trustworthy', 'The important links are scope, inventory and approval.',
    ['Transactional reservations protect available stock.', 'Typed AI tools return bounded evidence.', 'Registered recovery needs appropriate approval and verification.'],
    'support-evidence', 'Contrast an evidence-backed observation with a speculative explanation. Discuss the stored warehouse reference.'],
  ['System architecture', 'Each service has a defined trust boundary.',
    ['ngrok and Caddy serve the same-origin demo.', 'Spring owns authorization and the PostgreSQL transaction.', 'Keycloak authenticates users; FastAPI serves typed AI requests.'],
    '@system', 'Follow the browser to the gateway, then distinguish the identity, business, persistence and internal AI paths.'],
  ['Technology stack', 'A modular monolith and a bounded internal AI service.',
    ['React, TypeScript and Vite for the browser.', 'Java 21, Spring Boot, PostgreSQL and Flyway for warehouse state.', 'Python FastAPI, Keycloak OIDC, Playwright and GitHub Actions.'],
    null, 'Explain the choice of simple runtime processes and a single PostgreSQL transaction boundary for laptop development.'],
  ['The warehouse lifecycle', 'Physical checks and inventory changes happen in a defined order.',
    ['Set up scope and master data.', 'Receive and put away inventory.', 'Release demand, execute work and reconcile shipment.'],
    '@lifecycle', 'Trace one item through purchasing, receipt, allocation, pick and shipment. Mention conditional quality and replenishment.'],
  ['Inbound and inventory', 'Receiving and putaway make stock traceable.',
    ['Match purchase order and ASN quantities.', 'Record handling units, lots and serials where required.', 'Inspect balances, status, location and ledger movements.'],
    'inventory', 'Show where the actual receipt becomes visible stock and why availability can differ from on-hand.'],
  ['Outbound and wave planning', 'Plan demand against eligible stock and reserve it at release.',
    ['Check order eligibility, holds and demand.', 'Preview shared capacity and review shortages.', 'Commit reservations and create work in the release transaction.'],
    'wave-planner', 'Point to the preview. Explain that it is advisory until the release makes the actual stock commitment.'],
  ['Picking, packing and shipping', 'Execution evidence follows the handling unit.',
    ['Claim and confirm eligible picks.', 'Pack into cartons and stage for a load.', 'Confirm shipment after readiness checks and inspect the result.'],
    'shipment-confirmed', 'Show confirmed shipment evidence from the real synthetic test. Explain the confirmation prerequisite and stock checks.'],
  ['AI Copilot and SQL Workbench', 'Navigation and approved reads use registered tools.',
    ['Ask Copilot to open the Wave Planner.', 'Validate a read-only Workbench query against allowed projections.', 'Keep tenant and warehouse scope in the server.'],
    'copilot', 'Demonstrate a supported navigation intent. Distinguish provider configuration from the deterministic path.'],
  ['Support investigation and recovery', 'An investigation leads to an evidence-backed proposal.',
    ['Capture relevant job, order or delivery evidence.', 'Review a registered recovery plan and verify preconditions.', 'Record approval, execution attempt and resulting verification.'],
    'recovery', 'Use a synthetic incident and explain why an assessment does not cause a business write.'],
  ['Predictive intelligence and automation', 'Advisory model outputs and clearly marked simulators.',
    ['Forecasts and risk use versioned synthetic evidence.', 'The simulator exercises command, event and acknowledgement handling.', 'Physical device validation is outside the demo.'],
    'automation', 'Explain the difference between model evaluation, observed warehouse records and a simulated device result.'],
  ['Enterprise security', 'Every protected action has an identity, permission and scope.',
    ['Keycloak authorization code flow with PKCE.', 'JWT validation and active application grants.', 'Reviewer reads only; internal services stay private.'],
    '@ai', 'Identify the authorization points and describe independent backend checks when a UI action is hidden.'],
  ['Verification and performance', 'Actual regression results and bounded synthetic benchmarks.',
    ['101 Java tests and 133 Python tests passed.', 'Nine authenticated Edge scenarios passed.', 'V77 signed reads measured 70.06 requests/s and 45.65 ms P95.'],
    null, 'Use the hosted run as evidence. State that the benchmark applies only to its local synthetic workload.', [evidence, github + '/blob/main/docs/production-operations.md']],
  ['Deployment and CI/CD', 'The public demo and Linux image release have separate gates.',
    ['Free Windows demonstration uses the assigned ngrok hostname.', 'GitHub Actions runs regression, scans and image checks.', 'Registry publication requires the strict image gate.'],
    '@delivery', 'Explain the held registry and why source publishing does not imply deployment clearance.', [evidence]],
  ['Try the live demonstration', 'Explore the fictional warehouse as a restricted reviewer.',
    ['Open the public WarehouseOS demo', 'Use the reviewer instructions on the landing.', 'Read the source and manuals on GitHub'],
    'reviewer-item-master', 'Show the landing and navigate to the synthetic warehouse. Point out the read-only row actions, the first-visit page and the laptop dependency.', [demo, github]],
  ['Evidence and limitations', 'Verified coverage is 23 of 24 capabilities.',
    ['Public Gemini generation is disabled.', 'Production model accuracy and hardware certification require field evidence.', 'The public host needs to remain awake and online.'],
    null, 'Point to the release report for image-gate and Windows sign-in outcomes. Be explicit about the local hosting limit.'],
  ['Questions', 'Warehouse execution with a traceable path from action to evidence.',
    ['Inspect the operational procedures by role.', 'Review the catalog-backed architecture and ERDs.', 'Follow the signed end-to-end test and release evidence.'],
    'overview', 'Close by offering the source and submission package. Invite questions about a specific domain or security invariant.', [demo, github]],
];

const navy = '#162b43';
const blue = '#17569a';
const slate = '#465d72';
const light = '#eff5fb';
const line = '#d9e2ec';

function box(slide, name, left, top, width, height, fill, stroke = 'none') {
  return slide.shapes.add({ name, geometry: 'rect', position: { left, top, width, height },
    fill, line: { style: 'solid', fill: stroke, width: stroke === 'none' ? 0 : 1 } });
}

function label(slide, name, value, left, top, width, height, fontSize, color, bold = false) {
  const shape = slide.shapes.add({ name, geometry: 'textbox', position: { left, top, width, height },
    fill: 'none', line: { style: 'solid', fill: 'none', width: 0 } });
  shape.text = value;
  shape.text.style = { fontFamily: 'Arial', fontSize: `${fontSize}pt`, color, bold,
    insets: { left: 0, right: 0, top: 0, bottom: 0 },
  };
  return shape;
}

async function picture(slide, filename) {
  const bytes = await fs.readFile(path.join(repo, 'output/screenshots', filename + '.png'));
  slide.images.add({ blob: bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength),
    contentType: 'image/png', fit: 'contain', alt: 'WarehouseOS synthetic ' + filename + ' screen',
    position: { left: 525, top: 214, width: 682, height: 360 },
  });
  label(slide, 'Exhibit caption', 'Verified synthetic application screen', 528, 589, 645, 25, 11, slate);
}

const graphPanels = {
  '@system': [['Public HTTPS', 'ngrok → Caddy → React'], ['Application', 'Caddy → Spring → PostgreSQL'],
    ['Identity and AI', 'Keycloak OIDC · Loopback FastAPI']],
  '@lifecycle': [['Inbound', 'PO → ASN → Receive → Putaway'], ['Release', 'Order → Plan → Allocate'],
    ['Execution', 'Pick → Pack → Stage → Ship']],
  '@ai': [['Identity', 'Keycloak → scoped Spring request'], ['Read tools', 'Typed plan → approved evidence'],
    ['Recovery', 'Policy → approval → verification']],
  '@delivery': [['Regression', 'Java · Python · Edge · Flyway'], ['Images', 'Compose smoke · strict Trivy'],
    ['Delivery', 'Gate and approval → registry']],
};

function panel(slide, graph) {
  graphPanels[graph].forEach(([heading, copy], index) => {
    const top = 228 + 118 * index;
    box(slide, heading + ' panel', 536, top, 655, 95, light, line);
    label(slide, heading + ' heading', heading, 558, top + 13, 594, 28, 17, blue, true);
    label(slide, heading + ' detail', copy, 558, top + 49, 594, 28, 19, navy);
  });
}

async function makeSlide(entry, index) {
  const [title, subtitle, points, exhibit, cue, citations = [github]] = entry;
  const slide = deck.slides.add();
  slide.background.fill = '#ffffff';
  label(slide, 'Product label', 'WAREHOUSEOS', 72, 54, 310, 26, 12, blue, true);
  label(slide, 'Title', title, 72, 91, 1136, 64, index === 0 ? 43 : 34, navy, true);
  label(slide, 'Subtitle', subtitle.replace(/\.$/, ''), 72, 158, 1120, 42, 18, slate);
  points.forEach((point, pointIndex) => {
    const top = 233 + (exhibit ? 122 : 117) * pointIndex;
    box(slide, 'Point marker', 74, top + 11, 8, 8, blue);
    const link = index === 17 && (pointIndex === 0 ? demo : pointIndex === 2 ? github : null);
    const shape = label(slide, 'Key point ' + (pointIndex + 1), point, 96, top, exhibit ? 398 : 1040,
      exhibit ? 94 : 69, 20, link ? blue : navy);
    if (link) {
      shape.hyperlink = { uri: link, isExternal: true };
    }
  });
  if (exhibit?.startsWith('@')) {
    panel(slide, exhibit);
  } else if (exhibit) {
    await picture(slide, exhibit);
  }
  box(slide, 'Footer rule', 72, 650, 1136, 1, line);
  label(slide, 'Deck footer', 'Harsh Kumar  /  Hackathon submission', 72, 668, 900, 24, 10, slate);
  label(slide, 'Page indicator', String(index + 1).padStart(2, '0') + ' / 20', 1130, 668, 78, 24, 10, slate);
  slide.speakerNotes.text = makeSpeakerNotesParagraphs({ cues: [cue], sources: citations });
}

await fs.mkdir(staging, { recursive: true });
await fs.mkdir(output, { recursive: true });
for (const [index, entry] of slides.entries()) {
  await makeSlide(entry, index);
}
const candidate = path.join(staging, 'candidate.pptx');
const finalFolder = await fs.mkdtemp(path.join(staging, 'verified-'));
const stagedDeck = path.join(finalFolder, 'WarehouseOS_Hackathon_Presentation.pptx');
await (await PresentationFile.exportPptx(deck)).save(candidate);
for (const [index, slide] of deck.slides.items.entries()) {
  const png = await deck.export({ slide, format: 'png', scale: 1 });
  await fs.writeFile(path.join(staging, `slide-${String(index + 1).padStart(2, '0')}.png`),
    new Uint8Array(await png.arrayBuffer()));
}
await finalizePresentation({ workspaceDir: repo, candidatePath: candidate, finalPath: stagedDeck,
  explicitTotalSlideCount: 20, pythonExecutable: python,
  integrityValidatorPath: path.join(skillDirectory, 'container_tools/inspect_presentation_package_integrity.py'),
  layoutValidatorPath: path.join(skillDirectory, 'container_tools/inspect_presentation_layout_geometry.py'),
  layoutArgs: ['--expected-slide-size-emu', '12192000,6858000'],
  fontPolicy: { basis: 'design', families: ['Arial'] },
  verifyArtifactToolImport: true,
  receiptPath: path.join(staging, path.basename(finalFolder) + '.validation.json'),
});
await fs.copyFile(stagedDeck, path.join(output, path.basename(stagedDeck)));
