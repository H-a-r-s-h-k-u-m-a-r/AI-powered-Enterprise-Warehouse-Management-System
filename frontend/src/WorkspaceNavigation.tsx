import { Link, useLocation } from 'react-router-dom'
import { Icon } from './Ui'
import type { IconName } from './Ui'

export type WorkspaceLink = { label: string; path: string; icon: IconName; allowed?: boolean }
export type WorkspaceGroup = { label: string; links: WorkspaceLink[] }

export function WorkspaceNavigation({ groups, mobileOpen, closeMobile }: {
  groups: WorkspaceGroup[]; mobileOpen: boolean; closeMobile: () => void
}) {
  const { pathname } = useLocation()
  const active = groups.flatMap(group => group.links).filter(link => link.allowed
    && (pathname === link.path || pathname.startsWith(link.path + '/')
      || link.path === '/outbound/waves/planner' && (pathname === '/outbound/waves' || pathname.startsWith('/outbound/waves/'))))
    .sort((a, b) => b.path.length - a.path.length)[0]?.path

  return <aside className="workspace-navigation" id="workspace-navigation" data-mobile-open={mobileOpen}>
    <nav aria-label="Application">
      {groups.map(group => {
        const links = group.links.filter(link => link.allowed)
        return links.length > 0 && <div className="navigation-group" key={group.label}>
          <p className="navigation-label">{group.label}</p>
          <ul>{links.map(link => <li key={link.path}>
            <Link to={link.path} aria-label={link.label} title={link.label}
              aria-current={active === link.path ? 'page' : undefined} onClick={closeMobile}>
              <Icon name={link.icon} /><span>{link.label}</span>
            </Link>
          </li>)}</ul>
        </div>
      })}
    </nav>
  </aside>
}
