import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { Brand, Icon } from './Ui'
import type { IconName } from './Ui'

const repository = 'https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System'

const operations: { icon: IconName; title: string; description: string }[] = [
  { icon: 'inbound', title: 'Receiving and putaway', description: 'Track purchase orders and ASNs, confirm receipts, and direct stock to eligible locations.' },
  { icon: 'inventory', title: 'Inventory control', description: 'Work with available stock, reservations, lot balances, cycle counts, and adjustments.' },
  { icon: 'waves', title: 'Outbound planning', description: 'Review order demand and shortages, plan waves, and release reservation-backed work.' },
  { icon: 'truck', title: 'Execution and shipping', description: 'Confirm picks, pack cartons, verify loads, and track shipments through dispatch.' },
  { icon: 'integration', title: 'Console and Integrator', description: 'Monitor scheduled jobs, exchange messages, and investigate delivery attempts.' },
  { icon: 'automation', title: 'Warehouse automation', description: 'Use simulator-backed pick-to-light, sorter, and printing workflows.' },
]

const intelligence: typeof operations = [
  { icon: 'spark', title: 'AI Copilot', description: 'Ask warehouse questions and open scoped operational records in context.' },
  { icon: 'database', title: 'SQL Workbench', description: 'Inspect approved database views and run validated read-only queries.' },
  { icon: 'support', title: 'Support and Recovery', description: 'Investigate incidents with evidence and route recovery proposals for approval.' },
  { icon: 'chart', title: 'AI Intelligence', description: 'Review demand forecasts and advisory risks with model and evidence history.' },
]

type DemoAccess = { username: string; password: string }

function DemoCredentials() {
  const [access, setAccess] = useState<DemoAccess>()
  useEffect(() => {
    const request = new AbortController()
    fetch('/demo-access.json', { signal: request.signal, cache: 'no-store' }).then(async response => {
      if (!response.ok || !response.headers.get('content-type')?.includes('application/json')) return
      const result: Partial<DemoAccess> = await response.json()
      if (!request.signal.aborted && typeof result.username === 'string' && typeof result.password === 'string') {
        setAccess({ username: result.username, password: result.password })
      }
    }).catch(() => { /* An ordinary installation has no public reviewer. */ })
    return () => request.abort()
  }, [])

  if (!access) return null
  return <section className="demo-access" aria-label="Demo credentials">
    <div className="demo-heading"><Icon name="lock" /><h2>Demo access</h2></div>
    <dl><div><dt>Username</dt><dd><code>{access.username}</code></dd></div>
      <div><dt>Password</dt><dd><code>{access.password}</code></dd></div></dl>
    <p>Restricted reviewer account with synthetic warehouse data.</p>
  </section>
}

function Capabilities({ entries }: { entries: typeof operations }) {
  return <div className="landing-feature-grid">{entries.map(entry => <article key={entry.title}>
    <span className="feature-icon"><Icon name={entry.icon} size={21} /></span>
    <div><h3>{entry.title}</h3><p>{entry.description}</p></div>
  </article>)}</div>
}

export function Landing() {
  return <div className="landing">
    <header className="landing-header">
      <div className="landing-width">
        <Link to="/" aria-label="WarehouseOS home"><Brand /></Link>
        <nav aria-label="Product">
          <a href="#capabilities">Capabilities</a>
          <a href="#intelligence">AI tools</a>
          <a className="landing-github" href={repository}><span>GitHub</span><Icon name="external" size={15} /></a>
        </nav>
        <Link className="button landing-launch" to="/login">Open workspace<Icon name="arrow" size={16} /></Link>
      </div>
    </header>
    <main className="landing-main">
      <section className="landing-width landing-hero" aria-labelledby="landing-title">
        <div className="hero-copy">
          <p className="product-category">Enterprise warehouse management</p>
          <h1 id="landing-title">Warehouse operations from dock to dispatch</h1>
          <p className="hero-description">Manage receiving, inventory, wave planning, and shipping in one workspace. Investigate exceptions with AI tools that respect your warehouse permissions.</p>
          <div className="hero-actions">
            <Link className="button primary" to="/login">Open live demo<Icon name="arrow" size={16} /></Link>
            <a className="button" href="#capabilities">Explore capabilities</a>
          </div>
          <DemoCredentials />
        </div>
        <figure className="hero-preview">
          <div className="preview-caption"><Icon name="overview" size={16} /><span>WarehouseOS workspace</span></div>
          <img src="/screenshots/workspace.png" width="1280" height="720" alt="WarehouseOS workspace showing a synthetic warehouse in the application" fetchPriority="high" />
        </figure>
      </section>
      <section className="landing-band" id="capabilities" aria-labelledby="capabilities-title">
        <div className="landing-width landing-section">
          <div className="landing-section-intro"><h2 id="capabilities-title">Warehouse capabilities</h2>
            <p>Follow demand, inventory, and execution across the warehouse.</p></div>
          <Capabilities entries={operations} />
        </div>
      </section>
      <section className="landing-width landing-section intelligence-section" id="intelligence" aria-labelledby="intelligence-title">
        <div>
          <div className="landing-section-intro"><h2 id="intelligence-title">AI for warehouse operations</h2>
            <p>Investigate exceptions, find evidence, and review recommendations within your assigned scope.</p></div>
          <Capabilities entries={intelligence} />
        </div>
        <figure className="hero-preview secondary-preview">
          <div className="preview-caption"><Icon name="box" size={16} /><span>Item Master</span></div>
          <img src="/screenshots/item-master.png" width="1280" height="720" loading="lazy" alt="WarehouseOS Item Master with a verified synthetic item record" />
        </figure>
      </section>
    </main>
    <footer className="landing-footer"><div className="landing-width">
      <Brand />
      <span>Developed by Harsh Kumar</span>
      <a href={`${repository}/tree/main/output/pdf`}>Operational manuals<Icon name="external" size={15} /></a>
    </div></footer>
  </div>
}
