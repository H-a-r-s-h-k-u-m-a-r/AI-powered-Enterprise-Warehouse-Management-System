import { createRoot } from 'react-dom/client'
import { BrowserRouter, Route, Routes } from 'react-router-dom'
import { Shell } from './Shell'
import { Landing } from './Landing'
import './styles.css'
import './landing.css'

const root = document.getElementById('root')
if (!root) throw new Error('Missing application root')

createRoot(root).render(<BrowserRouter><Routes>
  <Route path="/" element={<Landing />} />
  <Route path="*" element={<Shell />} />
</Routes></BrowserRouter>)
