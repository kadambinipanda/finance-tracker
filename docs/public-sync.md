# Publish approved changes to the public portfolio

The private `finance-tracker` repository remains the development repository. The publisher copies selected code changes to `finance-tracker-portfolio` with a new commit and your GitHub noreply address. It uses your existing GitHub Git sign-in and the Dockerized Gitleaks scanner. Run these commands from the private checkout in PowerShell 7 with Docker running.

## Preview and approve

1. Commit the changes you want to publish. Copy the commit IDs from `git log --oneline`. When publishing dependent changes, list the earlier commit first.
2. Run the preview with the selected commit IDs.

   ```powershell
   .\scripts\Sync-PublicPortfolio.ps1 -Commit abc1234,def5678
   ```

3. Open the printed `.patch` file under the ignored `backend/target/public-sync/` directory. Review every added line for personal details, transaction samples, credentials, and machine-specific URLs. The script screens for common secrets and personal identifiers, and rejects financial documents, binary files, and paths outside the public source list.
4. If the patch is ready for public release, run the exact command printed by the preview. The `-Approval` fingerprint ties your approval to those commits, the public base, and the resulting code. If the public branch moves or the selection changes, run a new preview and review the new patch.

Select ordinary commits that apply cleanly to the public branch. If an approved commit includes private-only material, make a separate commit with just the public changes. The publisher lives in the private repository and leaves ignored configuration and data local.

For extra checks against particular account identifiers or other sensitive strings, put `PRIVATE_TEXT_1=...` entries in an ignored `.env.public-sync` file using sequential names such as `PRIVATE_TEXT_2`. Values must be at least six characters long.
