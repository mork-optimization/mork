# Preparing OpenStack workers for AutoLLM

## Example cloud-config for a worker or image builder

This example adapts a conventional SSH-user cloud-config to install the worker toolchain. It assumes Ubuntu 24.04 with the `universe`, updates, and security repositories enabled. Ubuntu provides [OpenJDK 25 packages](https://packages.ubuntu.com/noble-updates/openjdk-25-jdk-headless) for this release; confirm availability for your image's architecture and mirrors. The stable `/opt/jdk-25` path is used by the SSH configuration below.

Save this as `bootstrap-worker.yaml` in your infrastructure repository. Replace the SSH-key placeholder with your own public key; the cloud's keypair injection normally covers the default cloud user, not the additional `mork` account. The default user remains available for administration. Cloud-init performs installation as root, while Mork executes as the unprivileged `mork` user.

```yaml
#cloud-config
users:
  - default
  - name: ubuntu
    shell: /bin/bash
    lock_passwd: true
    ssh_authorized_keys:
      # Replace with your own key! This is mine!
      - ssh-rsa AAAAB3NzaC1yc2EAAAADAQABAAACAQDJe05YOIjubIzmfvapP5hVBG8cLxC0YEE2CoWK9wqRdxHYiuAm7qjHwK5QKvDmM8iRWHl9OTvD8t9Tvv2VMAdxdeaAkHvrpaCB9KNdU4raDcMRiV4couIK2jHX1ywmaeyO8DPh62k7q/ZJQTiD7e/B1glN2Y0256m44rn53FP5Ljr1KuwU4x7yp4wGAb43dAcKfWYzbfMBC9k3W7b2IXPbWiY2g8Dv3o4XNpOgEnHe3VrvAQj+wVgZ2U7HFFGEiayhz+v1a2zp3jt53Hg1BA6bxNz/onPS9gqotChnCFEXgiqS8MS60sEGGtZ1IEuIG2/WLTJ++vX9TrukfyBVGh7alUcBYwbGWHEyujYvVqSoND5AgH1kQTkAIpHpbN61JEqaNOMn1pK7V7vlsWSPzdUUQnYl87+rnzku3hzB0j4a75A/TA7oZuVDsXlNvNa/FMn8L7gekaYLkbe8zxK3bmyZWmm7wNvTGz/wimMmQ2mHc3+ZzpKsnufpVEm/OdLADKvhmlFH6IHLAGDVLFTR6yzTzw61xkJQXvHLNfbFGg6kr4k1Z+WZRclyA0Sfq+XahhJDma9IpfIXmD17i+9G3TDpcSyfWMvNv6daO3mijAxqCE/JRkOFoK/ny4mghsUc8Qpe+M2mhA5z6s0UDRHhfABeWUrJ4mOEYm0T9gawec0YqQ==

ssh_pwauth: false
timezone: Europe/Madrid

# Apply updates during provisioning, before qualification and measurements.
package_update: true
package_upgrade: true
package_reboot_if_required: false

packages:
  - openssh-server
  - ca-certificates
  - curl
  - wget
  - unzip
  - git
  - openjdk-25-jdk-headless
  - r-base
  - r-base-dev
  - build-essential
  - libcurl4-openssl-dev
  - libssl-dev
  - libxml2-dev
  - python3
  - python3-venv
  - python3-systemd
  - fail2ban

write_files:
  - path: /etc/fail2ban/jail.d/mork.local
    permissions: '0644'
    content: |
      [sshd]
      enabled = true
      backend = systemd

runcmd:
  - ["systemctl", "enable", "--now", "fail2ban", "unattended-upgrades"]
  - |
      set -eu
      curl -fsSL --retry 5 --retry-delay 3 \
        https://tailscale.com/install.sh \
        -o /run/install-tailscale.sh
      sh /run/install-tailscale.sh
      systemctl enable --now tailscaled
      tailscale up --auth-key=tskey-auth-yourKEY # Using tailscale is optional, replace with your authentication key
```

Before launching, you can validate the saved file on a Linux host with cloud-init using `cloud-init schema --config-file bootstrap-worker.yaml`. Then boot one disposable VM and check `cloud-init status --wait`, `/var/log/cloud-init-output.log`, and the recorded tool versions. YAML and shell syntax checks alone do not test package availability, SSH access, or successful provisioning on your cluster.

The example intentionally does not enable unattended upgrades during measurements. This is a policy for dedicated experiment VMs: patch or rebuild between campaigns, and qualify the resulting environment again. After provisioning, check `/var/run/reboot-required` and complete any required reboot before validation and image capture. `package_reboot_if_required: false` keeps cloud-init from unexpectedly restarting a worker.

APT and CRAN resolve available versions at image-build time. This makes the first setup convenient, but it is not a dependency lockfile: retain the resulting image ID and version records, then pin repository/package snapshots or restore an R lockfile for repeatable rebuilds. The example's distribution OpenJDK is also a different JVM from GraalVM; compare it in a new qualified environment rather than treating it as the original campaign's runtime. The image includes Python on every worker for convenience; it is required only on the screening target.

Use `--user-data bootstrap-worker.yaml` for a fresh stock image. Once a verified image already contains the toolchain, use the smaller first-boot configuration below, which only injects access and prepares the workspace. Do not pass the full bootstrap again to every clone and resolve a different software environment at each launch. Neither configuration launches an experiment; Mork stages the selected application and remote runner later.

## Choose resources and connectivity

Select a flavor with enough CPUs and memory for the configured worker count. If you request 32 Mork workers, choose at least 32 vCPUs and check actual CPU availability during the pilot. Automatic Mork workers use half the visible processors; set `workers: 32` explicitly when that is the intended allocation. The configured Java heap is shared by evaluation workers, not allocated once per worker. Allow additional RAM for the JVM, R, builds, and the OS, and size it from a pilot rather than treating a fixed heap as a universal requirement.

For time-limited comparisons, ask the cluster administrator about a flavor using dedicated CPUs (`hw:cpu_policy=dedicated`). Shared vCPUs can contend with other tenants. CPU pinning depends on the cloud configuration and available quota; an identical image and flavor do not establish identical host performance. See [Nova CPU policies](https://docs.openstack.org/nova/latest/admin/cpu-topologies.html#customizing-instance-cpu-pinning-policies).

Keep worker types consistent where practical, avoid maintenance and background provisioning during measurements, and retain host provenance. CPU availability matters to the TSPTW feasibility-search deadline; more VMs do not guarantee that each evaluation receives more CPU time. Keep SOTA and proposal comparisons on their assigned VM and reports grouped by target.

Provide SSH access from the controller using private networking, a VPN, a bastion, or floating IPs. Permit TCP 22 from that access path in the security group. The evaluation JVM and R communicate on worker loopback; their ports do not need public ingress. Workers need access to package/artifact mirrors when their build caches are incomplete.

Use a dedicated workspace, for example `/home/mork/autollm`, with enough disk for several source checkouts, Maven cache, frozen artifacts, and comparison evidence. For disposable VMs, consider a persistent volume for that directory and retain the controller's collected evidence separately. Do not delete an assigned VM before its work and evidence have been reconciled.

## Launch workers through the CLI

Install `python-openstackclient` on your provisioning host in its own Python environment. Configure an OpenStack cloud profile, preferably with an application credential, outside the Mork repository. The CLI reads `clouds.yaml` from locations including `~/.config/openstack`; authentication details and permissions come from your cloud. See [client configuration](https://docs.openstack.org/python-openstackclient/latest/configuration/index.html) and [application-credential authentication](https://docs.openstack.org/python-openstackclient/latest/cli/authentication.html#v3applicationcredential).

Discover the available resources first:

```bash
openstack --os-cloud research image list
openstack --os-cloud research flavor list
openstack --os-cloud research network list
openstack --os-cloud research security group list
openstack --os-cloud research quota show
```

Import your controller's existing **public** SSH key once, using its actual path:

```bash
openstack --os-cloud research keypair create \
  --public-key ~/.ssh/id_ed25519.pub mork-controller
```

After preparing a worker image, the following external shell example creates two workers. Replace the cloud, image, flavor, network, and security-group names with your values. Use the recorded image ID so later image builds cannot silently change the environment.

```bash
for name in mork-worker-01 mork-worker-02; do
  openstack --os-cloud research server create \
    --image WORKER_IMAGE_ID \
    --flavor WORKER_FLAVOR_ID \
    --network WORKER_NETWORK_ID \
    --key-name mork-controller \
    --security-group mork-ssh \
    --user-data worker-cloud-init.yaml \
    --wait "$name"
done
```

The CLI supports [server creation and SSH keypairs](https://docs.openstack.org/python-openstackclient/latest/cli/command-objects/compute/v2/index.html). Check existing server IDs before retrying an interrupted provisioning operation; the example loop is not an idempotent fleet manager.

For the prebuilt image above, `worker-cloud-init.yaml` injects the execution user's current key and prepares the workspace; dependencies are already in the image:

```yaml
#cloud-config
users:
  - default
  - name: mork
    shell: /bin/bash
    lock_passwd: true
    ssh_authorized_keys:
      - ssh-ed25519 REPLACE_WITH_YOUR_PUBLIC_KEY
ssh_pwauth: false
runcmd:
  - [install, -d, -o, mork, -g, mork, -m, '0750', /home/mork/autollm]
```

`server create --wait` waits for the server operation, not all guest provisioning. Once SSH is reachable, run `ssh mork@WORKER_ADDRESS 'cloud-init status --wait'` and inspect any nonzero exit. See [cloud-init status](https://docs.cloud-init.io/en/latest/reference/cli.html#status). Establish SSH host trust through your normal cloud access process, then verify `ssh -o BatchMode=yes mork@WORKER_ADDRESS true` from the actual controller host.

Floating IP allocation or bastion setup depends on the cluster. Generate SSH aliases and a Mork server list from your external provisioning tool's recorded server IDs and reachable addresses; Mork itself needs only the resulting SSH definitions.

## Build a reusable image

Start with a clean builder VM from a supported Linux cloud image. Install the software above, configure a stable toolchain path, and verify a representative TSPTW build as the same unprivileged user that will run experiments. Populate that user's Maven cache before capturing the image. Include reusable tools and third-party dependency caches; let Mork supply each campaign's committed sources, runner, and frozen inputs.

For an initial manual image, prepare the builder for cloning: remove provisioning credentials, build-time authorized keys, experiment data, and cached cloud metadata; arrange unique SSH host keys on first boot. In a disposable builder, `sudo cloud-init clean --logs --machine-id` resets cloud-init state and the machine identity. It is not a complete credential or SSH-key cleanup procedure. See [cloud-init image cleanup](https://docs.cloud-init.io/en/latest/reference/cli.html#clean).

Shut down the cleaned builder without booting it again, then capture it:

```bash
openstack --os-cloud research server image create \
  --name mork-worker-jdk25-v1 --wait mork-image-builder
```

Boot a new VM from the returned image and verify first-boot initialization, injected SSH access, tool versions, and a build before using it for experiments. For a volume-backed builder, image creation also involves volume snapshots; retain the backing snapshots required by the image. See [Nova image creation semantics](https://docs.openstack.org/api-ref/compute/#create-image-createimage-action).

For repeated image builds, use [Packer's OpenStack builder](https://developer.hashicorp.com/packer/integrations/hashicorp/openstack/latest/components/builder/openstack) in your infrastructure repository. It provisions a temporary VM and captures a reusable image. Keep the base image ID, provisioner scripts, and selected dependency versions under version control; read credentials from your cloud profile. Wait for cloud-init before provisioning, perform clone cleanup last, and validate a fresh clone before promoting its image ID.

A small external automation layout is sufficient:

```text
infrastructure/
  worker-image.pkr.hcl        # Packer image recipe
  provision-worker.sh        # Install pinned toolchain and packages
  verify-worker.sh           # Check versions and representative build
  worker-cloud-init.yaml     # First-boot workspace configuration
  launch-workers.sh          # CLI creation, readiness and SSH inventory
```

These are suggested files to maintain externally. An infrastructure tool such as Terraform can replace the launch script if you need tracked fleet state; it remains independent of Mork. Publish a new image version when dependencies change and keep existing campaign workers on their qualified environment.

## Verify and register the pool

From the controller, verify each server's noninteractive environment:

```bash
ssh mork@WORKER_ADDRESS 'java -version'
ssh mork@WORKER_ADDRESS 'javac -version'
ssh mork@WORKER_ADDRESS 'git --version'
ssh mork@WORKER_ADDRESS 'Rscript --vanilla -' <<'RSCRIPT'
for (p in c("irace", "httr", "jsonlite")) {
  stopifnot(requireNamespace(p, quietly=TRUE))
}
RSCRIPT
```

Also check the selected Maven wrapper and a representative build. On the screening server, verify that `/opt/mork-selector/bin/python` imports the packages in the pinned requirements. Ensure `JAVA_HOME`, `PATH`, and any `R_LIBS_USER` override are correct for the execution user; shell startup files alone may not configure noninteractive workloads.

Then populate the normal [AutoLLM SSH configuration](autollm.md#remote-execution-over-ssh). For example, one entry in `execution.ssh.servers` is:

```json
{
  "id": "worker-01",
  "host": "mork@mork-worker-01",
  "workspace": "/home/mork/autollm",
  "javaExecutable": "/opt/jdk-25/bin/java",
  "workers": 32,
  "environment": {
    "JAVA_HOME": "/opt/jdk-25",
    "PATH": "/opt/jdk-25/bin:/usr/local/bin:/usr/bin:/bin",
    "MORK_SELECTOR_PYTHON": "/opt/mork-selector/bin/python"
  }
}
```

The hostname must resolve from the controller or be an SSH alias. Set `screeningServerId` to the chosen entry and configure the controller-local runner artifact. Run the helper's `campaign probe --config ...` against the complete configuration, inspect every target's prerequisites, then perform the draft's baseline check. Mork verifies the build, dependency contents, metadata, frozen selection, and probes during qualification; a VM being `ACTIVE` is not sufficient.

For a campaign already running, the existing `target add --campaign ID --id worker-01 --server worker-01.json` enrolls an externally created server. Drain and reconcile a target through Mork before decommissioning it with OpenStack. Trials stay pinned to their assigned target; replacing a VM with a different host at the same address is not transparent recovery. Keep the assigned VM or explicitly resolve that interrupted trial before removal.

Use fresh API/checkpoint/runner v3 campaign workspaces. Preparing these VMs does not migrate an older campaign or resolve an algorithm's failure to find feasibility before its deadline.
