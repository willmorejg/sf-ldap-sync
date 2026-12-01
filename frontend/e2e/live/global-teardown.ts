import { E2E_DN, deleteEntry } from './directory-user';

export default function globalTeardown(): void {
  deleteEntry(E2E_DN);
}
