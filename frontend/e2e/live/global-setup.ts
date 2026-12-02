import { createUser, newPassword } from './directory-user';

/** Creates the test user. Workers inherit process.env, which is how the tests get the passwords. */
export default function globalSetup(): void {
  process.env['E2E_INITIAL_PASSWORD'] = newPassword();
  process.env['E2E_PASSWORD'] = newPassword();
  createUser(process.env['E2E_INITIAL_PASSWORD']);
}
